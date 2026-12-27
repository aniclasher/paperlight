package org.paperlight.ereader.reader

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.ParcelFileDescriptor
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.animation.DecelerateInterpolator
import org.paperlight.ereader.data.CoverCache
import org.paperlight.ereader.data.PageTurnMode
import org.paperlight.ereader.data.PrefsManager
import org.paperlight.ereader.parsers.ZipArchive
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

/**
 * High-speed native CBZ comic/manga viewer.
 *
 * Optimizations & Features:
 * 1. Background ZIP decoding + 3-page LRU cache & adjacent page prefetch (zero UI-thread stalls).
 * 2. Natural numeric filename sorting (e.g. page2.jpg before page10.jpg).
 * 3. Pinch-to-zoom, double-tap zoom, pan, smooth page transitions, and left-edge brightness drag.
 * 4. Optional Right-to-Left (Manga) reading direction.
 */
class CbzReaderView(
    context: Context,
    private val prefs: PrefsManager,
    private val file: File?
) : View(context) {

    var onCenterTap: (() -> Unit)? = null
    var onPageChanged: ((pageIndex: Int, pageCount: Int) -> Unit)? = null
    var onBrightnessDrag: ((deltaFraction: Float) -> Unit)? = null

    private val decodeExecutor = Executors.newSingleThreadExecutor()
    private val released = AtomicBoolean(false)
    private val loadGen = AtomicInteger(0)
    private val drawLock = Any()

    private var archive: ZipArchive? = null
    @Volatile private var entries: List<ZipArchive.ArchiveEntry> = emptyList()
    private val pageCache = LinkedHashMap<Int, Bitmap>(4, 0.75f, true)

    @Volatile private var currentBitmap: Bitmap? = null
    @Volatile private var prevBitmap: Bitmap? = null
    private var animProgress = 1f
    private var animDir = 1
    private var pageAnimator: ValueAnimator? = null

    private var currentPage = 0
    private var scale = 1f
    private var offsetX = 0f
    private var offsetY = 0f
    private var downX = 0f
    private var downY = 0f
    private var lastY = 0f
    private var isDraggingBrightness = false
    private val dst = RectF()
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)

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
            }
            invalidate()
            return true
        }

        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            if (isDraggingBrightness) return true
            val frac = e.x / width.coerceAtLeast(1)
            val rtl = prefs.cbzRtlMode
            val goLeft = { if (rtl) nextPage() else prevPage() }
            val goRight = { if (rtl) prevPage() else nextPage() }
            when (prefs.tapZoneMode) {
                1 -> when {
                    frac < 0.30f -> goRight()
                    frac > 0.70f -> goLeft()
                    else -> onCenterTap?.invoke()
                }
                2 -> when {
                    frac < 0.30f || frac > 0.70f -> nextPage()
                    else -> onCenterTap?.invoke()
                }
                else -> when {
                    frac < 0.30f -> goLeft()
                    frac > 0.70f -> goRight()
                    else -> onCenterTap?.invoke()
                }
            }
            return true
        }

        override fun onFling(e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float): Boolean {
            if (isDraggingBrightness) return false
            if (scale <= 1.05f && abs(velocityX) > abs(velocityY) && abs(velocityX) > 300f) {
                val rtl = prefs.cbzRtlMode
                val goNext = if (rtl) velocityX > 0 else velocityX < 0
                if (goNext) nextPage() else prevPage()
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

    val pageCount: Int get() = entries.size.coerceAtLeast(1)
    fun currentPageIndex(): Int = currentPage

    private fun clampPan() {
        val maxX = width * (scale - 1f) * 0.55f
        val maxY = height * (scale - 1f) * 0.55f
        offsetX = offsetX.coerceIn(-maxX, maxX)
        offsetY = offsetY.coerceIn(-maxY, maxY)
    }

    fun applyThemeBackground() {
        setBackgroundColor(prefs.effectiveTheme(context).bg)
        invalidate()
    }

    fun open(initialPage: Int) {
        val target = file ?: return
        applyThemeBackground()
        decodeExecutor.execute {
            if (released.get()) return@execute
            try {
                openArchiveAndShow(ZipArchive.open(target), initialPage)
            } catch (_: Throwable) {
            }
        }
    }

    fun openDescriptor(pfd: ParcelFileDescriptor, initialPage: Int) {
        applyThemeBackground()
        decodeExecutor.execute {
            if (released.get()) {
                runCatching { pfd.close() }
                return@execute
            }
            try {
                openArchiveAndShow(ZipArchive.open(pfd), initialPage)
            } catch (_: Throwable) {
                runCatching { pfd.close() }
            }
        }
    }

    private fun openArchiveAndShow(zf: ZipArchive, initialPage: Int) {
        archive = zf
        val sorted = zf.listEntries()
            .filter { !it.isDirectory && it.name.substringAfterLast('.', "").lowercase() in IMAGE_EXTS }
            .sortedWith(NATURAL_ENTRY_COMPARATOR)
        entries = sorted
        val safeInit = initialPage.coerceIn(0, (sorted.size - 1).coerceAtLeast(0))
        post {
            if (released.get()) return@post
            currentPage = safeInit
            requestPageLoad(safeInit, direction = 0)
        }
    }

    fun goToPage(page: Int) {
        val safe = page.coerceIn(0, (entries.size - 1).coerceAtLeast(0))
        if (safe == currentPage && currentBitmap != null && currentBitmap?.isRecycled == false) return
        val visualDir = if (safe > currentPage) (if (prefs.cbzRtlMode) -1 else 1) else (if (prefs.cbzRtlMode) 1 else -1)
        currentPage = safe
        scale = 1f
        offsetX = 0f
        offsetY = 0f
        requestPageLoad(safe, direction = visualDir)
    }

    fun nextPage() {
        if (currentPage < entries.lastIndex) goToPage(currentPage + 1)
    }

    fun prevPage() {
        if (currentPage > 0) goToPage(currentPage - 1)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0 && currentBitmap == null) requestPageLoad(currentPage, direction = 0)
    }

    private fun requestPageLoad(pageIdx: Int, direction: Int) {
        val vw = width
        val vh = height
        if (vw <= 0 || vh <= 0 || released.get()) return
        val gen = loadGen.incrementAndGet()
        val lowRam = prefs.lowRamMode

        decodeExecutor.execute {
            if (released.get() || loadGen.get() != gen) return@execute
            val bmp = decodeOrGetCached(pageIdx, vw, vh, lowRam) ?: return@execute
            if (released.get() || loadGen.get() != gen) return@execute

            post {
                if (released.get() || loadGen.get() != gen) return@post
                val old = currentBitmap
                currentBitmap = bmp
                if (direction != 0 && old != null && !old.isRecycled && old !== bmp && !lowRam && prefs.pageTurnMode != PageTurnMode.INSTANT) {
                    startTransition(old, direction)
                } else {
                    prevBitmap = null
                    animProgress = 1f
                    invalidate()
                }
                onPageChanged?.invoke(pageIdx, entries.size.coerceAtLeast(1))
            }

            if (!lowRam && !released.get() && loadGen.get() == gen) {
                postDelayed({
                    if (released.get() || loadGen.get() != gen) return@postDelayed
                    decodeExecutor.execute {
                        if (released.get() || loadGen.get() != gen) return@execute
                        if (pageIdx + 1 < entries.size) decodeOrGetCached(pageIdx + 1, vw, vh, false)
                        if (!released.get() && loadGen.get() == gen && pageIdx - 1 >= 0) {
                            decodeOrGetCached(pageIdx - 1, vw, vh, false)
                        }
                    }
                }, 80L)
            }
        }
    }

    private fun decodeOrGetCached(pageIdx: Int, vw: Int, vh: Int, lowRam: Boolean): Bitmap? {
        val cached = synchronized(drawLock) { pageCache[pageIdx] }
        if (cached != null && !cached.isRecycled) return cached
        val zf = archive ?: return null
        val entry = entries.getOrNull(pageIdx) ?: return null
        return try {
            val bytes = zf.readEntryBytes(entry, 24L * 1024L * 1024L) ?: return null
            val reqW = if (lowRam) vw else (vw * 1.35f).toInt().coerceAtMost(2048)
            val reqH = if (lowRam) vh else (vh * 1.35f).toInt().coerceAtMost(2800)
            val bmp = CoverCache.decodeDownsampledBytes(bytes, reqW, reqH, lowRam) ?: return null

            val maxEntries = if (lowRam) 1 else 3
            synchronized(drawLock) {
                if (released.get()) {
                    if (!bmp.isRecycled) bmp.recycle()
                    return null
                }
                pageCache[pageIdx] = bmp
                val it = pageCache.entries.iterator()
                while (pageCache.size > maxEntries && it.hasNext()) {
                    val eldest = it.next()
                    if (eldest.key != pageIdx && eldest.value !== currentBitmap && eldest.value !== prevBitmap) {
                        if (!eldest.value.isRecycled) eldest.value.recycle()
                        it.remove()
                    }
                }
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
            val s = minOf(width / bw, height / bh) * scale
            val dw = bw * s
            val dh = bh * s
            val left = (width - dw) / 2f + offsetX + xShift
            val top = (height - dh) / 2f + offsetY
            dst.set(left, top, left + dw, top + dh)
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
        loadGen.incrementAndGet()
        pageAnimator?.cancel()
        synchronized(drawLock) {
            currentBitmap = null
            prevBitmap = null
        }
        decodeExecutor.execute {
            synchronized(drawLock) {
                pageCache.values.forEach { if (!it.isRecycled) it.recycle() }
                pageCache.clear()
            }
            try { archive?.close() } catch (_: Throwable) {}
            archive = null
        }
        decodeExecutor.shutdown()
    }

    companion object {
        private val IMAGE_EXTS = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp")

        /** Natural numeric comparator so page2.jpg sorts before page10.jpg. */
        private val NATURAL_ENTRY_COMPARATOR = Comparator<ZipArchive.ArchiveEntry> { a, b ->
            compareNatural(a.name.lowercase(), b.name.lowercase())
        }

        private fun compareNatural(s1: String, s2: String): Int {
            var i = 0
            var j = 0
            val n1 = s1.length
            val n2 = s2.length
            while (i < n1 && j < n2) {
                val c1 = s1[i]
                val c2 = s2[j]
                if (c1.isDigit() && c2.isDigit()) {
                    var e1 = i
                    while (e1 < n1 && s1[e1].isDigit()) e1++
                    var e2 = j
                    while (e2 < n2 && s2[e2].isDigit()) e2++
                    val num1 = s1.substring(i, e1).trimStart('0')
                    val num2 = s2.substring(j, e2).trimStart('0')
                    if (num1.length != num2.length) return num1.length - num2.length
                    val cmp = num1.compareTo(num2)
                    if (cmp != 0) return cmp
                    i = e1
                    j = e2
                } else {
                    if (c1 != c2) return c1 - c2
                    i++
                    j++
                }
            }
            return (n1 - i) - (n2 - j)
        }
    }
}
