package org.paperlight.reader.reader

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import org.paperlight.reader.data.CoverCache
import org.paperlight.reader.data.PrefsManager
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import kotlin.math.abs

/**
 * Lightweight native CBZ comic viewer using single-page downsampled decoding.
 */
class CbzReaderView(
    context: Context,
    private val prefs: PrefsManager,
    private val file: File
) : View(context) {

    var onCenterTap: (() -> Unit)? = null
    var onPageChanged: ((pageIndex: Int, pageCount: Int) -> Unit)? = null

    private var zip: ZipFile? = null
    private val entries = ArrayList<ZipEntry>()
    private var currentBitmap: Bitmap? = null
    private var currentPage = 0
    private val dst = RectF()
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)

    private val gestureDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            val frac = e.x / width.coerceAtLeast(1)
            when {
                frac < 0.30f -> prevPage()
                frac > 0.70f -> nextPage()
                else -> onCenterTap?.invoke()
            }
            return true
        }

        override fun onFling(e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float): Boolean {
            if (abs(velocityX) > abs(velocityY) && abs(velocityX) > 300f) {
                if (velocityX < 0) nextPage() else prevPage()
                return true
            }
            return false
        }
    })

    val pageCount: Int get() = entries.size.coerceAtLeast(1)
    fun currentPageIndex(): Int = currentPage

    fun open(initialPage: Int) {
        try {
            val zf = ZipFile(file)
            zip = zf
            entries.clear()
            entries.addAll(
                zf.entries().asSequence()
                    .filter { !it.isDirectory && it.name.substringAfterLast('.', "").lowercase() in IMAGE_EXTS }
                    .sortedBy { it.name.lowercase() }
                    .toList()
            )
            currentPage = initialPage.coerceIn(0, (entries.size - 1).coerceAtLeast(0))
            setBackgroundColor(prefs.theme.bg)
            loadCurrentPage()
        } catch (_: Throwable) {
        }
    }

    fun goToPage(page: Int) {
        currentPage = page.coerceIn(0, (entries.size - 1).coerceAtLeast(0))
        loadCurrentPage()
    }

    fun nextPage() {
        if (currentPage < entries.lastIndex) goToPage(currentPage + 1)
    }

    fun prevPage() {
        if (currentPage > 0) goToPage(currentPage - 1)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0 && currentBitmap == null) loadCurrentPage()
    }

    private fun loadCurrentPage() {
        val zf = zip ?: return
        val entry = entries.getOrNull(currentPage) ?: return
        if (width <= 0 || height <= 0) return
        try {
            val bytes = zf.getInputStream(entry).use { it.readBytes() }
            currentBitmap?.recycle()
            currentBitmap = CoverCache.decodeDownsampledBytes(bytes, width, height, prefs.lowRamMode)
            invalidate()
            onPageChanged?.invoke(currentPage, entries.size)
        } catch (_: Throwable) {
        }
    }

    override fun onDraw(canvas: Canvas) {
        val bmp = currentBitmap ?: return
        val bw = bmp.width.toFloat()
        val bh = bmp.height.toFloat()
        val s = minOf(width / bw, height / bh)
        val dw = bw * s
        val dh = bh * s
        val left = (width - dw) / 2f
        val top = (height - dh) / 2f
        dst.set(left, top, left + dw, top + dh)
        canvas.drawBitmap(bmp, null, dst, paint)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        gestureDetector.onTouchEvent(event)
        return true
    }

    fun release() {
        currentBitmap?.recycle()
        currentBitmap = null
        try { zip?.close() } catch (_: Throwable) {}
        zip = null
    }

    companion object {
        private val IMAGE_EXTS = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp")
    }
}
