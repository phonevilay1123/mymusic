package la.mymusic.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import com.google.android.material.color.MaterialColors
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Ten vertical EQ sliders in one view, like a hardware graphic equalizer.
 * Drag any column up or down; a smooth curve joins the knobs. Values are in dB.
 */
class EqBandsView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
) : View(context, attrs) {

    var onChange: ((band: Int, db: Float) -> Unit)? = null

    private val count = AudioEffects.BAND_COUNT
    private val maxDb = AudioEffects.MAX_DB
    private val gains = FloatArray(count)

    private val dp = resources.displayMetrics.density
    private val primary = MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary)
    private val onSurface = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurface)
    private val variant = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurfaceVariant)
    private val trackColor = MaterialColors.getColor(this, com.google.android.material.R.attr.colorSurfaceContainerHighest)

    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = trackColor; strokeWidth = 6 * dp; strokeCap = Paint.Cap.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = primary; strokeWidth = 6 * dp; strokeCap = Paint.Cap.ROUND
    }
    private val knob = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = primary }
    private val knobRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt(); style = Paint.Style.STROKE; strokeWidth = 2.5f * dp
    }
    private val zeroLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = variant; alpha = 70; strokeWidth = 1 * dp
        pathEffect = android.graphics.DashPathEffect(floatArrayOf(4 * dp, 4 * dp), 0f)
    }
    private val curve = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = primary; style = Paint.Style.STROKE; strokeWidth = 2 * dp; alpha = 160
    }
    private val curveFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = variant; textSize = 11 * resources.displayMetrics.scaledDensity
        textAlign = Paint.Align.CENTER
    }
    private val value = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = onSurface; textSize = 11 * resources.displayMetrics.scaledDensity
        textAlign = Paint.Align.CENTER; isFakeBoldText = true
    }

    private val topPad = 26 * dp      // room for the dB value
    private val bottomPad = 26 * dp   // room for the frequency
    private var activeBand = -1
    private var lastStep = 0

    fun setGains(g: FloatArray) {
        g.copyInto(gains, endIndex = count.coerceAtMost(g.size))
        invalidate()
    }

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        alpha = if (enabled) 1f else 0.4f
    }

    private fun colX(i: Int): Float {
        val w = width - paddingLeft - paddingRight
        return paddingLeft + w * (i + 0.5f) / count
    }

    private val trackTop get() = paddingTop + topPad
    private val trackBottom get() = height - paddingBottom - bottomPad

    private fun yOf(db: Float): Float {
        val t = (maxDb - db) / (2 * maxDb)
        return trackTop + (trackBottom - trackTop) * t
    }

    private fun dbOf(y: Float): Float {
        val t = ((y - trackTop) / (trackBottom - trackTop)).coerceIn(0f, 1f)
        val db = maxDb - t * 2 * maxDb
        return (db * 2).roundToInt() / 2f   // 0.5 dB steps
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = resolveSize((260 * dp).toInt(), heightMeasureSpec)
        setMeasuredDimension(w, h)
    }

    override fun onDraw(canvas: Canvas) {
        val zeroY = yOf(0f)
        canvas.drawLine(paddingLeft.toFloat(), zeroY, (width - paddingRight).toFloat(), zeroY, zeroLine)

        // Smooth response curve under the knobs.
        val path = Path()
        val pts = (0 until count).map { colX(it) to yOf(gains[it]) }
        path.moveTo(paddingLeft.toFloat(), pts.first().second)
        path.lineTo(pts.first().first, pts.first().second)
        for (i in 1 until count) {
            val (x0, y0) = pts[i - 1]
            val (x1, y1) = pts[i]
            val mx = (x0 + x1) / 2
            path.cubicTo(mx, y0, mx, y1, x1, y1)
        }
        path.lineTo((width - paddingRight).toFloat(), pts.last().second)
        val area = Path(path).apply {
            lineTo((width - paddingRight).toFloat(), trackBottom)
            lineTo(paddingLeft.toFloat(), trackBottom)
            close()
        }
        curveFill.shader = LinearGradient(
            0f, trackTop, 0f, trackBottom,
            (primary and 0x00FFFFFF) or 0x40000000, primary and 0x00FFFFFF, Shader.TileMode.CLAMP,
        )
        canvas.drawPath(area, curveFill)
        canvas.drawPath(path, curve)

        for (i in 0 until count) {
            val x = colX(i)
            val y = yOf(gains[i])
            canvas.drawLine(x, trackTop, x, trackBottom, track)
            if (abs(gains[i]) >= 0.25f) canvas.drawLine(x, zeroY, x, y, fill)
            val r = if (i == activeBand) 11 * dp else 9 * dp
            canvas.drawCircle(x, y, r, knob)
            canvas.drawCircle(x, y, r, knobRing)

            val g = gains[i]
            val txt = if (abs(g) < 0.25f) "0" else String.format(Locale.US, "%+.1f", g).removeSuffix(".0")
            canvas.drawText(txt, x, paddingTop + 16 * dp, value)

            val hz = AudioEffects.frequencies[i]
            val f = if (hz >= 1000) "${hz / 1000}k" else "$hz"
            canvas.drawText(f, x, height - paddingBottom - 8 * dp, label)
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!isEnabled) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val w = (width - paddingLeft - paddingRight).toFloat()
                activeBand = (((e.x - paddingLeft) / w) * count).toInt().coerceIn(0, count - 1)
                lastStep = (gains[activeBand] * 2).roundToInt()
                parent?.requestDisallowInterceptTouchEvent(true)
                update(e.y)
            }
            MotionEvent.ACTION_MOVE -> if (activeBand >= 0) update(e.y)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                activeBand = -1
                parent?.requestDisallowInterceptTouchEvent(false)
                invalidate()
            }
        }
        return true
    }

    private fun update(y: Float) {
        val db = dbOf(y)
        if (db == gains[activeBand]) { invalidate(); return }
        gains[activeBand] = db
        val step = (db * 2).roundToInt()
        if (step != lastStep && (step % 2 == 0)) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        lastStep = step
        onChange?.invoke(activeBand, db)
        invalidate()
    }
}
