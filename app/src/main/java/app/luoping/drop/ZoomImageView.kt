package app.luoping.drop

import android.content.Context
import android.graphics.Matrix
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import androidx.appcompat.widget.AppCompatImageView
import kotlin.math.max
import kotlin.math.min

class ZoomImageView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : AppCompatImageView(context, attrs) {
    private val matrix = Matrix()
    private val saved = Matrix()
    private val detector = ScaleGestureDetector(context, ScaleListener())
    private var minScale = 1f
    private var maxScale = 6f
    private var mode = NONE
    private var lastX = 0f
    private var lastY = 0f

    init {
        scaleType = ScaleType.MATRIX
        imageMatrix = matrix
    }

    override fun setImageDrawable(drawable: Drawable?) {
        super.setImageDrawable(drawable)
        post { fit() }
    }

    override fun setImageBitmap(bm: android.graphics.Bitmap?) {
        super.setImageBitmap(bm)
        post { fit() }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        fit()
    }

    fun fit() {
        val d = drawable ?: return
        if (width == 0 || height == 0) return
        val dw = d.intrinsicWidth.toFloat()
        val dh = d.intrinsicHeight.toFloat()
        if (dw <= 0 || dh <= 0) return
        val scale = min(width / dw, height / dh)
        minScale = scale
        maxScale = scale * 8f
        matrix.reset()
        matrix.postScale(scale, scale)
        matrix.postTranslate((width - dw * scale) / 2f, (height - dh * scale) / 2f)
        imageMatrix = matrix
    }

    private fun clamp() {
        val d = drawable ?: return
        if (width == 0 || height == 0) return
        val dw = d.intrinsicWidth.toFloat()
        val dh = d.intrinsicHeight.toFloat()
        if (dw <= 0 || dh <= 0) return
        val values = FloatArray(9)
        matrix.getValues(values)
        val s = values[Matrix.MSCALE_X]
        val contentW = dw * s
        val contentH = dh * s
        values[Matrix.MTRANS_X] = if (contentW <= width) {
            (width - contentW) / 2f
        } else {
            values[Matrix.MTRANS_X].coerceIn(width - contentW, 0f)
        }
        values[Matrix.MTRANS_Y] = if (contentH <= height) {
            (height - contentH) / 2f
        } else {
            values[Matrix.MTRANS_Y].coerceIn(height - contentH, 0f)
        }
        matrix.setValues(values)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        detector.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                saved.set(matrix)
                lastX = event.x
                lastY = event.y
                mode = DRAG
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                saved.set(matrix)
                mode = ZOOM
            }
            MotionEvent.ACTION_MOVE -> {
                if (mode == DRAG && event.pointerCount == 1 && !detector.isInProgress) {
                    matrix.set(saved)
                    matrix.postTranslate(event.x - lastX, event.y - lastY)
                    clamp()
                    imageMatrix = matrix
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_CANCEL -> {
                mode = NONE
                saved.set(matrix)
            }
        }
        return true
    }

    private inner class ScaleListener : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            val values = FloatArray(9)
            matrix.getValues(values)
            val current = values[Matrix.MSCALE_X]
            var factor = detector.scaleFactor
            val next = current * factor
            if (next < minScale) factor = minScale / current
            if (next > maxScale) factor = maxScale / current
            matrix.postScale(factor, factor, detector.focusX, detector.focusY)
            clamp()
            imageMatrix = matrix
            return true
        }
    }

    companion object {
        private const val NONE = 0
        private const val DRAG = 1
        private const val ZOOM = 2
    }
}
