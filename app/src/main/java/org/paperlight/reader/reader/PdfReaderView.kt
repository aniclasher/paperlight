package org.paperlight.reader.reader

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import org.paperlight.reader.data.PrefsManager
import java.io.File
import kotlin.math.abs

/**
 * Native Android PdfRenderer viewer with zero bundled native library overhead.
 * Renders one page at a time using RGB_565 in Low-RAM mode to stay fast on 2 GB RAM devices.
 */
class PdfReaderView(
    context: Context,
    private val prefs: PrefsManager,
    private val file: File
) : View(context) {

    var onCenterTap: (() -> Unit)? = null
    var onPageChanged: ((pageIndex: Int, pageCount: Int) -> Unit)? = null

    private var pfd: ParcelFileDescriptor? = null
    private var renderer: PdfRenderer? = null
    private var currentBitmap: Bitmap? = null
    private var currentPage = 0
    private var renderedPage = -1

    private var scale = 1f
    private var offsetX = 0f
    private var offsetY = 0f
    private val dst = RectF()
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)

    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            scale = (scale * detector.scaleFactor).coerceIn(1f, 3.5f)
            if (scale <= 1.01f) {
                offsetX = 0f
                offsetY = 0f
            }
            invalidate()
            return true
        }
    })

    private val gestureDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDoubleTap(e: MotionEvent): Boolean {
            scale = if (scale > 1.2f) 1f else 2.2f
            if (scale == 1f) {
                offsetX = 0f
                offsetY = 0f
            }
            invalidate()
            return true
        }

        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            val frac = e.x / width.coerceAtLeast(1)
            when {
                frac < 0.28f -> prevPage()
                frac > 0.72f -> nextPage()
                else -> onCenterTap?.invoke()
            }
            return true
        }

        override fun onFling(e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float): Boolean {
            if (scale <= 1.05f && abs(velocityX) > abs(velocityY) && abs(velocityX) > 350f) {
                if (velocityX < 0) nextPage() else prevPage()
                return true
            }
            return false
        }

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
            if (scale > 1.05f) {
                offsetX -= distanceX
                offsetY -= distanceY
                val maxX = width * (scale - 1f) * 0.5f
                val maxY = height * (scale - 1f) * 0.5f
                offsetX = offsetX.coerceIn(-maxX, maxX)
                offsetY = offsetY.coerceIn(-maxY, maxY)
                invalidate()
                return true
            }
            return false
        }
    })

    val pageCount: Int
        get() = renderer?.pageCount ?: 1

    fun open(initialPage: Int) {
        try {
            pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            renderer = PdfRenderer(pfd!!)
            currentPage = initialPage.coerceIn(0, (pageCount - 1).coerceAtLeast(0))
            applyThemeFilter()
            renderCurrentPage()
        } catch (_: Throwable) {
        }
    }

    fun applyThemeFilter() {
        val theme = prefs.theme
        setBackgroundColor(theme.bg)
        paint.colorFilter = if (theme.isDark) {
            // Subtle dark-mode inversion for comfortable night PDF reading
            ColorMatrixColorFilter(
                ColorMatrix(
                    floatArrayOf(
                        -0.9f, 0f, 0f, 0f, 235f,
                        0f, -0.9f, 0f, 0f, 235f,
                        0f, 0f, -0.9f, 0f, 235f,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
            )
        } else null
        invalidate()
    }

    fun goToPage(page: Int) {
        val safe = page.coerceIn(0, (pageCount - 1).coerceAtLeast(0))
        if (safe == currentPage && renderedPage == safe) return
        currentPage = safe
        scale = 1f
        offsetX = 0f
        offsetY = 0f
        renderCurrentPage()
    }

    fun nextPage() {
        if (currentPage < pageCount - 1) goToPage(currentPage + 1)
    }

    fun prevPage() {
        if (currentPage > 0) goToPage(currentPage - 1)
    }

    fun currentPageIndex(): Int = currentPage

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0) renderCurrentPage()
    }

    private fun renderCurrentPage() {
        val r = renderer ?: return
        if (width <= 0 || height <= 0 || r.pageCount == 0) return
        val page = r.openPage(currentPage.coerceIn(0, r.pageCount - 1))
        val targetW = (if (prefs.lowRamMode) width else (width * 1.25f).toInt()).coerceIn(240, 1800)
        val aspect = page.height.toFloat() / page.width.coerceAtLeast(1)
        val targetH = (targetW * aspect).toInt().coerceIn(240, 2600)

        currentBitmap?.recycle()
        val cfg = if (prefs.lowRamMode) Bitmap.Config.RGB_565 else Bitmap.Config.ARGB_8888
        val bmp = Bitmap.createBitmap(targetW, targetH, cfg)
        bmp.eraseColor(Color.WHITE)
        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        page.close()

        currentBitmap = bmp
        renderedPage = currentPage
        invalidate()
        onPageChanged?.invoke(currentPage, r.pageCount)
    }

    override fun onDraw(canvas: Canvas) {
        val bmp = currentBitmap ?: return
        val bw = bmp.width.toFloat()
        val bh = bmp.height.toFloat()
        val fitScale = minOf(width / bw, height / bh) * scale
        val drawW = bw * fitScale
        val drawH = bh * fitScale
        val left = (width - drawW) / 2f + offsetX
        val top = (height - drawH) / 2f + offsetY
        dst.set(left, top, left + drawW, top + drawH)
        canvas.drawBitmap(bmp, null, dst, paint)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        gestureDetector.onTouchEvent(event)
        return true
    }

    fun release() {
        currentBitmap?.recycle()
        currentBitmap = null
        try { renderer?.close() } catch (_: Throwable) {}
        try { pfd?.close() } catch (_: Throwable) {}
        renderer = null
        pfd = null
    }
}
