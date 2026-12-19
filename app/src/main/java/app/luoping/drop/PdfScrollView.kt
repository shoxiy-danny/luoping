package app.luoping.drop

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.OverScroller
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.min

class PdfScrollView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {
    private val renderLock = Any()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val bitmaps = LinkedHashMap<Int, Bitmap>()
    private val inFlight = HashSet<Int>()
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val dest = RectF()
    private val scroller = OverScroller(context)
    private val gap = 8f * resources.displayMetrics.density

    private var executor = Executors.newSingleThreadExecutor()
    private var renderer: PdfRenderer? = null
    private var descriptor: ParcelFileDescriptor? = null
    private var pageWidths = FloatArray(0)
    private var pageHeights = FloatArray(0)
    private var maxPageWidth = 1f
    private var scale = 1f
    private var minScale = 1f
    private var offsetX = 0f
    private var offsetY = 0f
    private var generation = 0
    private var closed = true

    private val scaleDetector = ScaleGestureDetector(context, ScaleListener())
    private val gestureDetector = GestureDetector(context, GestureListener())

    fun setDocument(renderer: PdfRenderer, descriptor: ParcelFileDescriptor) {
        release()
        closed = false
        executor = Executors.newSingleThreadExecutor()
        this.renderer = renderer
        this.descriptor = descriptor
        val count = renderer.pageCount
        pageWidths = FloatArray(count)
        pageHeights = FloatArray(count)
        var widest = 1f
        synchronized(renderLock) {
            for (i in 0 until count) {
                val page = renderer.openPage(i)
                pageWidths[i] = page.width.toFloat().coerceAtLeast(1f)
                pageHeights[i] = page.height.toFloat().coerceAtLeast(1f)
                widest = max(widest, pageWidths[i])
                page.close()
            }
        }
        maxPageWidth = widest
        scale = 0f
        offsetX = 0f
        offsetY = 0f
        fitIfReady()
        requestVisiblePages()
        invalidate()
    }

    fun release() {
        closed = true
        generation++
        executor.shutdownNow()
        try {
            executor.awaitTermination(400, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        synchronized(renderLock) {
            try {
                renderer?.close()
            } catch (_: Exception) {
            }
            renderer = null
            try {
                descriptor?.close()
            } catch (_: Exception) {
            }
            descriptor = null
        }
        for (bmp in bitmaps.values) bmp.recycle()
        bitmaps.clear()
        inFlight.clear()
        pageWidths = FloatArray(0)
        pageHeights = FloatArray(0)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        fitIfReady()
        requestVisiblePages()
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(Color.WHITE)
        if (pageCount() == 0 || width == 0) return
        var y = offsetY
        for (i in 0 until pageCount()) {
            val pageW = pageWidths[i] * scale
            val pageH = pageHeights[i] * scale
            val x = offsetX + (maxPageWidth * scale - pageW) / 2f
            if (y + pageH > 0 && y < height) {
                val bmp = bitmaps[i]
                if (bmp != null && !bmp.isRecycled) {
                    dest.set(x, y, x + pageW, y + pageH)
                    canvas.drawBitmap(bmp, null, dest, paint)
                }
            }
            y += pageH + gap
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        parent?.requestDisallowInterceptTouchEvent(true)
        scaleDetector.onTouchEvent(event)
        if (!scaleDetector.isInProgress) {
            gestureDetector.onTouchEvent(event)
        }
        return true
    }

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            offsetX = scroller.currX.toFloat()
            offsetY = scroller.currY.toFloat()
            clamp()
            requestVisiblePages()
            postInvalidateOnAnimation()
        }
    }

    private fun pageCount(): Int = pageWidths.size

    private fun contentWidth(): Float = maxPageWidth * scale

    private fun contentHeight(): Float {
        if (pageCount() == 0) return 0f
        var h = 0f
        for (i in 0 until pageCount()) {
            h += pageHeights[i] * scale
            if (i < pageCount() - 1) h += gap
        }
        return h
    }

    private fun fitIfReady() {
        if (width <= 0 || pageCount() == 0) return
        minScale = width / maxPageWidth
        if (scale < minScale || scale == 0f) scale = minScale
        clamp()
        invalidate()
    }

    private fun clamp() {
        if (width <= 0 || height <= 0 || pageCount() == 0) return
        val contentW = contentWidth()
        val contentH = contentHeight()
        offsetX = if (contentW <= width) {
            (width - contentW) / 2f
        } else {
            offsetX.coerceIn(width - contentW, 0f)
        }
        offsetY = if (contentH <= height) {
            0f
        } else {
            offsetY.coerceIn(height - contentH, 0f)
        }
    }

    private fun maxScale(): Float = minScale * 5f

    private fun visibleRange(): IntRange {
        if (pageCount() == 0) return IntRange.EMPTY
        var first = 0
        var last = pageCount() - 1
        var y = offsetY
        var found = false
        for (i in 0 until pageCount()) {
            val pageH = pageHeights[i] * scale
            val visible = y + pageH > 0 && y < height
            if (visible) {
                if (!found) {
                    first = i
                    found = true
                }
                last = i
            } else if (found && y >= height) {
                break
            }
            y += pageH + gap
        }
        if (!found) return 0 until 1
        val from = (first - 1).coerceAtLeast(0)
        val to = (last + 1).coerceAtMost(pageCount() - 1)
        return from..to
    }

    private fun requestVisiblePages() {
        if (closed || pageCount() == 0) return
        val keep = visibleRange()
        val it = bitmaps.entries.iterator()
        while (it.hasNext()) {
            val e = it.next()
            if (e.key !in keep) {
                e.value.recycle()
                it.remove()
            }
        }
        for (i in keep) {
            if (bitmaps.containsKey(i) || i in inFlight) continue
            inFlight.add(i)
            val gen = generation
            executor.execute {
                val bmp = renderPage(i)
                mainHandler.post {
                    inFlight.remove(i)
                    if (closed || gen != generation) {
                        bmp?.recycle()
                        return@post
                    }
                    if (bmp == null) return@post
                    if (i !in visibleRange()) {
                        bmp.recycle()
                        return@post
                    }
                    bitmaps.remove(i)?.recycle()
                    bitmaps[i] = bmp
                    invalidate()
                }
            }
        }
    }

    private fun renderPage(index: Int): Bitmap? {
        if (closed) return null
        synchronized(renderLock) {
            val r = renderer ?: return null
            if (closed || index !in 0 until r.pageCount) return null
            val page = r.openPage(index)
            try {
                val cap = 2048f
                val s = min(cap / page.width, cap / page.height).coerceAtMost(3f)
                val w = (page.width * s).toInt().coerceAtLeast(1)
                val h = (page.height * s).toInt().coerceAtLeast(1)
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                bmp.eraseColor(Color.WHITE)
                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                return bmp
            } catch (_: Exception) {
                return null
            } finally {
                page.close()
            }
        }
    }

    private inner class ScaleListener : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
            scroller.abortAnimation()
            return true
        }

        override fun onScale(detector: ScaleGestureDetector): Boolean {
            val old = scale
            val next = (old * detector.scaleFactor).coerceIn(minScale, maxScale())
            if (old <= 0f || next == old) return true
            val focusX = detector.focusX
            val focusY = detector.focusY
            val contentX = (focusX - offsetX) / old
            val contentY = (focusY - offsetY) / old
            scale = next
            offsetX = focusX - contentX * next
            offsetY = focusY - contentY * next
            clamp()
            invalidate()
            return true
        }

        override fun onScaleEnd(detector: ScaleGestureDetector) {
            requestVisiblePages()
        }
    }

    private inner class GestureListener : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean {
            if (!scroller.isFinished) scroller.abortAnimation()
            return true
        }

        override fun onScroll(
            e1: MotionEvent?,
            e2: MotionEvent,
            distanceX: Float,
            distanceY: Float,
        ): Boolean {
            if (scaleDetector.isInProgress) return false
            offsetX -= distanceX
            offsetY -= distanceY
            clamp()
            requestVisiblePages()
            invalidate()
            return true
        }

        override fun onFling(
            e1: MotionEvent?,
            e2: MotionEvent,
            velocityX: Float,
            velocityY: Float,
        ): Boolean {
            if (scaleDetector.isInProgress) return false
            clamp()
            val contentW = contentWidth()
            val contentH = contentHeight()
            val minX = if (contentW <= width) offsetX.toInt() else (width - contentW).toInt()
            val maxX = if (contentW <= width) offsetX.toInt() else 0
            val minY = if (contentH <= height) 0 else (height - contentH).toInt()
            val maxY = 0
            scroller.fling(
                offsetX.toInt(),
                offsetY.toInt(),
                velocityX.toInt(),
                velocityY.toInt(),
                minX,
                maxX,
                minY,
                maxY,
            )
            postInvalidateOnAnimation()
            return true
        }
    }
}
