package org.paperlight.ereader.reader

import android.animation.ValueAnimator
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
import android.view.animation.DecelerateInterpolator
import org.paperlight.ereader.data.PageTurnMode
import org.paperlight.ereader.data.PrefsManager
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

/**
 * Ultra-fast native Android PdfRenderer viewer with zero bundled native library overhead.
 *
 * v1.2.0 Speed Optimizations:
 * 1. Direct ParcelFileDescriptor streaming via ContentResolver — ZERO file copying for SAF PDFs!
 * 2. Fast 1.0x first-paint rendering (capped at 1440px in ARGB_8888, required by Android PdfRenderer).
 * 3. On-demand 1.75x high-res sharpening when the user zooms in (scale > 1.35f).
 * 4. Deferred adjacent-page prefetch (80ms delay) so the first page paints immediately with zero contention.
 * 5. Customizable tap zones (Standard / Inverted / One-Handed) + dark-mode filter + brightness drag.
 */
class PdfReaderView(
    context: Context,
    private val prefs: PrefsManager,
    private val file: File? = null
) : View(context) {

    var onCenterTap: (() -> Unit)? = null
    var onPageChanged: ((pageIndex: Int, pageCount: Int) -> Unit)? = null
    var onBrightnessDrag: ((deltaFraction: Float) -> Unit)? = null

    private val renderExecutor = Executors.newSingleThreadExecutor()
    private val released = AtomicBoolean(false)
    private val renderGen = AtomicInteger(0)
    private val drawLock = Any()

    private var pfd: ParcelFileDescriptor? = null
    private var renderer: PdfRenderer? = null
    @Volatile private var totalPages = 1

    private val pageCache = LinkedHashMap<Int, Bitmap>(4, 0.75f, true)
    @Volatile private var currentBitmap: Bitmap? = null
    @Volatile private var prevBitmap: Bitmap? = null
    private var animProgress = 1f
    private var animDir = 1
    private var pageAnimator: ValueAnimator? = null

    private var currentPage = 0
    private var renderedPage = -1
    private var currentBitmapHighRes = false

    private var scale = 1f
    private var offsetX = 0f
    private var offsetY = 0f
    private var downX = 0f
    private var downY = 0f
    private var lastY = 0f
    private var isDraggingBrightness = false
    private val dst = RectF()
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)

    private var pendingPrefetchRunnable: Runnable? = null

    private fun dp(v: Float): Float = v * resources.displayMetrics.density

    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            scale = (scale * detector.scaleFactor).coerceIn(1f, 3.8f)
            if (scale <= 1.02f) {
                scale = 1f
                offsetX = 0f
                offsetY = 0f
            } else {
                clampPan()
            }
            invalidate()
            return true
        }

        override fun onScaleEnd(detector: ScaleGestureDetector) {
            if (scale > 1.35f && !currentBitmapHighRes && !prefs.lowRamMode) {
                requestHighResUpgrade(currentPage)
            }
        }
    })

    private val gestureDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDoubleTap(e: MotionEvent): Boolean {
            if (isDraggingBrightness) return true
            if (scale > 1.2f) {
                scale = 1f
                offsetX = 0f
                offsetY = 0f
            } else {
                scale = 2.25f
                offsetX = (width * 0.5f - e.x) * (scale - 1f)
                offsetY = (height * 0.5f - e.y) * (scale - 1f)
                clampPan()
                if (!currentBitmapHighRes && !prefs.lowRamMode) {
                    requestHighResUpgrade(currentPage)
                }
            }
            invalidate()
            return true
        }

        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            if (isDraggingBrightness) return true
            val frac = e.x / width.coerceAtLeast(1)
            when (prefs.tapZoneMode) {
                1 -> when {
                    frac < 0.28f -> nextPage()
                    frac > 0.72f -> prevPage()
                    else -> onCenterTap?.invoke()
                }
                2 -> when {
                    frac < 0.30f || frac > 0.70f -> nextPage()
                    else -> onCenterTap?.invoke()
                }
                else -> when {
                    frac < 0.28f -> prevPage()
                    frac > 0.72f -> nextPage()
                    else -> onCenterTap?.invoke()
                }
            }
            return true
        }

        override fun onFling(e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float): Boolean {
            if (isDraggingBrightness) return false
            if (scale <= 1.05f && abs(velocityX) > abs(velocityY) && abs(velocityX) > 350f) {
                if (velocityX < 0) nextPage() else prevPage()
                return true
            }
            return false
        }

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
            if (isDraggingBrightness) return true
            if (scale > 1.05f) {
                offsetX -= distanceX
                offsetY -= distanceY
                clampPan()
                invalidate()
                return true
            }
            return false
        }
    })

    val pageCount: Int
        get() = totalPages.coerceAtLeast(1)

    private fun clampPan() {
        val maxX = width * (scale - 1f) * 0.55f
        val maxY = height * (scale - 1f) * 0.55f
        offsetX = offsetX.coerceIn(-maxX, maxX)
        offsetY = offsetY.coerceIn(-maxY, maxY)
    }

    /** Zero-copy open directly from a ContentResolver or local ParcelFileDescriptor. */
    fun openDescriptor(fd: ParcelFileDescriptor, initialPage: Int) {
        applyThemeFilter()
        renderExecutor.execute {
            if (released.get()) {
                try { fd.close() } catch (_: Throwable) {}
                return@execute
            }
            try {
                val r = PdfRenderer(fd)
                pfd = fd
                renderer = r
                totalPages = r.pageCount.coerceAtLeast(1)
                val safeInit = initialPage.coerceIn(0, (totalPages - 1).coerceAtLeast(0))
                post {
                    if (released.get()) return@post
                    currentPage = safeInit
                    requestPageRender(safeInit, direction = 0)
                }
            } catch (_: Throwable) {
                try { fd.close() } catch (_: Throwable) {}
            }
        }
    }

    /** Legacy File-based open (kept for compatibility). */
    fun open(initialPage: Int) {
        val targetFile = file ?: return
        applyThemeFilter()
        renderExecutor.execute {
            if (released.get()) return@execute
            try {
                val fd = ParcelFileDescriptor.open(targetFile, ParcelFileDescriptor.MODE_READ_ONLY)
                val r = PdfRenderer(fd)
                pfd = fd
                renderer = r
                totalPages = r.pageCount.coerceAtLeast(1)
                val safeInit = initialPage.coerceIn(0, (totalPages - 1).coerceAtLeast(0))
                post {
                    if (released.get()) return@post
                    currentPage = safeInit
                    requestPageRender(safeInit, direction = 0)
                }
            } catch (_: Throwable) {
            }
        }
    }

    fun applyThemeFilter() {
        val theme = prefs.effectiveTheme(context)
        setBackgroundColor(theme.bg)
        paint.colorFilter = if (theme.isDark) {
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
        val dir = if (safe > currentPage) 1 else -1
        currentPage = safe
        currentBitmapHighRes = false
        scale = 1f
        offsetX = 0f
        offsetY = 0f
        requestPageRender(safe, direction = dir)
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
        if (w > 0 && h > 0 && (w != oldw || h != oldh)) {
            clearCacheAsync()
            requestPageRender(currentPage, direction = 0)
        }
    }

    private fun clearCacheAsync() {
        renderExecutor.execute {
            synchronized(drawLock) {
                val active = currentBitmap
                val prev = prevBitmap
                val it = pageCache.entries.iterator()
                while (it.hasNext()) {
                    val bmp = it.next().value
                    if (bmp !== active && bmp !== prev && !bmp.isRecycled) {
                        bmp.recycle()
                        it.remove()
                    }
                }
            }
        }
    }

    private fun requestPageRender(pageIdx: Int, direction: Int) {
        val vw = width
        val vh = height
        if (vw <= 0 || vh <= 0 || released.get()) return
        pendingPrefetchRunnable?.let { removeCallbacks(it) }
        val gen = renderGen.incrementAndGet()
        val lowRam = prefs.lowRamMode

        renderExecutor.execute {
            if (released.get() || renderGen.get() != gen) return@execute
            val bmp = renderOrGetCached(pageIdx, vw, lowRam, highRes = false) ?: return@execute
            if (released.get() || renderGen.get() != gen) return@execute

            post {
                if (released.get() || renderGen.get() != gen) return@post
                val old = currentBitmap
                currentBitmap = bmp
                renderedPage = pageIdx
                currentBitmapHighRes = false
                if (direction != 0 && old != null && !old.isRecycled && old !== bmp && !lowRam && prefs.pageTurnMode != PageTurnMode.INSTANT) {
                    startTransition(old, direction)
                } else {
                    prevBitmap = null
                    animProgress = 1f
                    invalidate()
                }
                onPageChanged?.invoke(pageIdx, pageCount)

                // Defer background prefetch slightly so first-page paint & animations stay silky smooth
                if (!lowRam && !released.get()) {
                    val prefetch = Runnable {
                        if (released.get() || renderGen.get() != gen) return@Runnable
                        renderExecutor.execute {
                            if (released.get() || renderGen.get() != gen) return@execute
                            if (pageIdx + 1 < totalPages) renderOrGetCached(pageIdx + 1, vw, false, highRes = false)
                            if (renderGen.get() == gen && pageIdx - 1 >= 0) renderOrGetCached(pageIdx - 1, vw, false, highRes = false)
                        }
                    }
                    pendingPrefetchRunnable = prefetch
                    postDelayed(prefetch, 80L)
                }
            }
        }
    }

    /** Upgrades the currently displayed page to sharper 1.75x resolution when zoomed in. */
    private fun requestHighResUpgrade(pageIdx: Int) {
        val vw = width
        if (vw <= 0 || released.get()) return
        val gen = renderGen.get()
        renderExecutor.execute {
            if (released.get() || renderGen.get() != gen) return@execute
            val hiBmp = renderSinglePage(pageIdx, vw, highRes = true) ?: return@execute
            if (released.get() || renderGen.get() != gen) {
                hiBmp.recycle()
                return@execute
            }
            post {
                if (released.get() || renderGen.get() != gen || currentPage != pageIdx) {
                    hiBmp.recycle()
                    return@post
                }
                synchronized(drawLock) {
                    val oldCached = pageCache.put(pageIdx, hiBmp)
                    currentBitmap = hiBmp
                    currentBitmapHighRes = true
                    if (oldCached != null && oldCached !== hiBmp && oldCached !== prevBitmap && !oldCached.isRecycled) {
                        oldCached.recycle()
                    }
                }
                invalidate()
            }
        }
    }

    private fun renderOrGetCached(pageIdx: Int, viewW: Int, lowRam: Boolean, highRes: Boolean): Bitmap? {
        if (!highRes) {
            val cached = pageCache[pageIdx]
            if (cached != null && !cached.isRecycled) return cached
        }
        val bmp = renderSinglePage(pageIdx, viewW, highRes) ?: return null
        val maxEntries = if (lowRam) 1 else 3
        synchronized(drawLock) {
            val replaced = pageCache.put(pageIdx, bmp)
            if (replaced != null && replaced !== bmp && replaced !== currentBitmap && replaced !== prevBitmap && !replaced.isRecycled) {
                replaced.recycle()
            }
            val it = pageCache.entries.iterator()
            while (pageCache.size > maxEntries && it.hasNext()) {
                val eldest = it.next()
                if (eldest.key != pageIdx && eldest.value !== currentBitmap && eldest.value !== prevBitmap) {
                    if (!eldest.value.isRecycled) eldest.value.recycle()
                    it.remove()
                }
            }
        }
        return bmp
    }

    private fun renderSinglePage(pageIdx: Int, viewW: Int, highRes: Boolean): Bitmap? {
        val r = renderer ?: return null
        if (pageIdx !in 0 until r.pageCount) return null
        return try {
            val page = r.openPage(pageIdx)
            val targetW = if (highRes) {
                (viewW * 1.75f).toInt().coerceIn(360, 2160)
            } else {
                // Fast 1.0x display width (capped at 1440px) cuts render time by ~50% while staying crisp
                viewW.coerceIn(240, 1440)
            }
            val aspect = page.height.toFloat() / page.width.coerceAtLeast(1)
            val targetH = (targetW * aspect).toInt().coerceIn(240, if (highRes) 3200 else 2200)
            // Android's PdfRenderer.Page.render() strictly requires ARGB_8888 (RGB_565 throws IllegalArgumentException).
            val bmp = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
            try {
                bmp.eraseColor(Color.WHITE)
                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            } finally {
                page.close()
            }
            bmp
        } catch (_: Throwable) {
            null
        }
    }

    private fun startTransition(oldBmp: Bitmap, direction: Int) {
        pageAnimator?.cancel()
        prevBitmap = oldBmp
        animDir = direction
        animProgress = 0f
        val mode = prefs.pageTurnMode
        pageAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = if (mode == PageTurnMode.SLIDE) 170L else 140L
            interpolator = DecelerateInterpolator(1.6f)
            addUpdateListener {
                animProgress = it.animatedValue as Float
                if (animProgress >= 1f) prevBitmap = null
                invalidate()
            }
            start()
        }
    }

    private fun drawFittedBitmap(canvas: Canvas, bmp: Bitmap, xShift: Float, alpha: Int) {
        synchronized(drawLock) {
            if (bmp.isRecycled) return
            val bw = bmp.width.toFloat()
            val bh = bmp.height.toFloat()
            val fitScale = minOf(width / bw, height / bh) * scale
            val drawW = bw * fitScale
            val drawH = bh * fitScale
            val left = (width - drawW) / 2f + offsetX + xShift
            val top = (height - drawH) / 2f + offsetY
            dst.set(left, top, left + drawW, top + drawH)
            paint.alpha = alpha
            canvas.drawBitmap(bmp, null, dst, paint)
            paint.alpha = 255
        }
    }

    override fun onDraw(canvas: Canvas) {
        val bmp = currentBitmap ?: return
        val prev = prevBitmap
        if (prev != null && !prev.isRecycled && animProgress < 1f) {
            if (prefs.pageTurnMode == PageTurnMode.SLIDE) {
                val shift = width * animProgress * animDir
                drawFittedBitmap(canvas, prev, -shift, 255)
                drawFittedBitmap(canvas, bmp, (width * animDir) - shift, 255)
                return
            } else if (prefs.pageTurnMode == PageTurnMode.FADE) {
                drawFittedBitmap(canvas, prev, 0f, 255)
                drawFittedBitmap(canvas, bmp, 0f, (255 * animProgress).toInt().coerceIn(0, 255))
                return
            }
        }
        drawFittedBitmap(canvas, bmp, 0f, 255)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                lastY = event.y
                isDraggingBrightness = false
            }
            MotionEvent.ACTION_MOVE -> {
                val dy = event.y - lastY
                val totalDy = event.y - downY
                val totalDx = event.x - downX
                lastY = event.y
                if (scale <= 1.02f && event.pointerCount == 1 && downX < dp(36f) && abs(totalDy) > dp(16f) && abs(totalDy) > abs(totalDx)) {
                    isDraggingBrightness = true
                    onBrightnessDrag?.invoke(-dy / (height * 0.7f).coerceAtLeast(200f))
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (isDraggingBrightness) {
                    isDraggingBrightness = false
                    return true
                }
            }
        }
        scaleDetector.onTouchEvent(event)
        gestureDetector.onTouchEvent(event)
        return true
    }

    fun release() {
        if (!released.compareAndSet(false, true)) return
        pendingPrefetchRunnable?.let { removeCallbacks(it) }
        renderGen.incrementAndGet()
        pageAnimator?.cancel()
        synchronized(drawLock) {
            currentBitmap = null
            prevBitmap = null
        }
        renderExecutor.execute {
            synchronized(drawLock) {
                pageCache.values.forEach { if (!it.isRecycled) it.recycle() }
                pageCache.clear()
            }
            try { renderer?.close() } catch (_: Throwable) {}
            try { pfd?.close() } catch (_: Throwable) {}
            renderer = null
            pfd = null
        }
        renderExecutor.shutdown()
    }
}
