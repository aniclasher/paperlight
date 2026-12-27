package org.paperlight.ereader.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.paperlight.ereader.PaperlightApp
import org.paperlight.ereader.R
import org.paperlight.ereader.data.BookFormat
import org.paperlight.ereader.data.BookImageItem
import org.paperlight.ereader.data.CoverCache
import org.paperlight.ereader.parsers.ZipArchive
import java.io.File
import kotlin.math.abs

/**
 * Full-screen lazy-loading image gallery for browsing all illustrations inside a book.
 * Opens either from long-pressing any inline image in the reader or from the HUD "Images" button.
 * Supports pinch-to-zoom, double-tap zoom, swipe left/right, and a scrollable thumbnail grid view.
 */
class ImageGalleryActivity : Activity() {

    private val app by lazy { PaperlightApp.instance }
    private val mainHandler = Handler(Looper.getMainLooper())

    private var archive: ZipArchive? = null
    private var resolvedFile: File? = null
    private val images = ArrayList<BookImageItem>()
    private var currentIndex = 0
    private var showingGrid = false
    private var chromeVisible = true
    private lateinit var topBarView: LinearLayout

    private val thumbCache = object : LruCache<String, Bitmap>(4 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = (value.byteCount / 1024).coerceAtLeast(1)
    }

    private lateinit var root: FrameLayout
    private lateinit var viewer: ZoomImageView
    private lateinit var gridScroll: ScrollView
    private lateinit var gridContainer: LinearLayout
    private lateinit var titleText: TextView
    private lateinit var counterText: TextView
    private lateinit var modeBtn: ImageView
    private lateinit var captionText: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val filePath = intent.getStringExtra(EXTRA_FILE_PATH) ?: run { finish(); return }
        val fmtName = intent.getStringExtra(EXTRA_FORMAT) ?: BookFormat.EPUB.name
        val startKey = intent.getStringExtra(EXTRA_START_KEY)
        val startGrid = intent.getBooleanExtra(EXTRA_START_GRID, false)

        val fmt = BookFormat.fromString(fmtName)

        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK

        buildUi()
        loadImageListAsync(filePath, fmt, startKey, startGrid)
    }

    private fun buildUi() {
        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }

        viewer = ZoomImageView(this).apply {
            onSwipeNext = { showImage(currentIndex + 1) }
            onSwipePrev = { showImage(currentIndex - 1) }
            onSingleTap = { toggleChrome() }
        }
        root.addView(viewer, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        gridScroll = ScrollView(this).apply {
            visibility = View.GONE
            setBackgroundColor(Color.parseColor("#0D0D0D"))
        }
        gridContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(UiUtils.dp(this@ImageGalleryActivity, 10f), UiUtils.dp(this@ImageGalleryActivity, 68f), UiUtils.dp(this@ImageGalleryActivity, 10f), UiUtils.dp(this@ImageGalleryActivity, 28f))
        }
        gridScroll.addView(gridContainer)
        root.addView(gridScroll, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        // Translucent Top Bar
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.argb(170, 0, 0, 0))
            setPadding(UiUtils.dp(this@ImageGalleryActivity, 6f), UiUtils.dp(this@ImageGalleryActivity, 8f), UiUtils.dp(this@ImageGalleryActivity, 8f), UiUtils.dp(this@ImageGalleryActivity, 8f))
        }
        topBar.addView(UiUtils.iconButton(this, R.drawable.ic_back, Color.WHITE) {
            if (showingGrid && images.isNotEmpty()) {
                setGridMode(false)
            } else finish()
        })
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = UiUtils.dp(this@ImageGalleryActivity, 6f)
            }
        }
        titleText = TextView(this).apply {
            text = "Book Images"
            textSize = 15f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setTextColor(Color.WHITE)
        }
        counterText = TextView(this).apply {
            text = "Scanning…"
            textSize = 11.5f
            setTextColor(Color.parseColor("#BBBBBB"))
        }
        col.addView(titleText)
        col.addView(counterText)
        topBar.addView(col)

        modeBtn = UiUtils.iconButton(this, R.drawable.ic_grid, Color.WHITE) {
            setGridMode(!showingGrid)
        }
        topBar.addView(modeBtn)
        topBarView = topBar
        root.addView(topBar, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP))

        // Bottom Caption Bar
        captionText = TextView(this).apply {
            textSize = 12f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#DDDDDD"))
            setBackgroundColor(Color.argb(150, 0, 0, 0))
            setPadding(UiUtils.dp(this@ImageGalleryActivity, 16f), UiUtils.dp(this@ImageGalleryActivity, 10f), UiUtils.dp(this@ImageGalleryActivity, 16f), UiUtils.dp(this@ImageGalleryActivity, 12f))
        }
        root.addView(captionText, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))

        setContentView(root)
        UiUtils.applySystemBarPadding(root)
    }

    private fun toggleChrome() {
        if (showingGrid) return
        chromeVisible = !chromeVisible
        val vis = if (chromeVisible) View.VISIBLE else View.GONE
        topBarView.visibility = vis
        captionText.visibility = vis
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (showingGrid && images.isNotEmpty()) {
            setGridMode(false)
        } else {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }

    private fun loadImageListAsync(filePath: String, fmt: BookFormat, startKey: String?, startGrid: Boolean) {
        app.ioExecutor.execute {
            val found = ArrayList<BookImageItem>()
            if (fmt == BookFormat.EPUB || fmt == BookFormat.CBZ) {
                var opened: ZipArchive? = null
                val directPfd = org.paperlight.ereader.data.BookSource.openDirectPfdOrNull(this, filePath)
                if (directPfd != null) {
                    opened = try {
                        ZipArchive.open(directPfd)
                    } catch (_: Throwable) {
                        runCatching { directPfd.close() }
                        null
                    }
                }
                if (opened == null) {
                    val file = org.paperlight.ereader.data.BookSource.openAsReadableFile(this, filePath, fmt)
                    resolvedFile = file
                    if (file != null && file.exists()) {
                        opened = try { ZipArchive.open(file) } catch (_: Throwable) { null }
                    }
                }
                if (opened != null) {
                    if (isFinishing || isDestroyed) {
                        runCatching { opened.close() }
                        return@execute
                    }
                    archive = opened
                    for (ze in opened.listEntries()) {
                        if (!ze.isDirectory && isImageName(ze.name)) {
                            found.add(BookImageItem(ze.name, ze.name.substringAfterLast('/'), ze.size))
                        }
                    }
                    found.sortBy { it.key.lowercase() }
                }
            }
            mainHandler.post {
                if (isFinishing || isDestroyed) return@post
                images.clear()
                images.addAll(found)
                if (images.isEmpty()) {
                    Toast.makeText(this, "No images found in this book.", Toast.LENGTH_SHORT).show()
                    finish()
                    return@post
                }
                val startIdx = if (!startKey.isNullOrEmpty()) {
                    val clean = startKey.substringAfterLast('/').lowercase()
                    images.indexOfFirst {
                        it.key.equals(startKey, ignoreCase = true) ||
                            it.displayName.lowercase() == clean
                    }.coerceAtLeast(0)
                } else 0
                currentIndex = startIdx
                if (startGrid) {
                    setGridMode(true)
                } else {
                    setGridMode(false)
                    showImage(currentIndex)
                }
            }
        }
    }

    private fun setGridMode(grid: Boolean) {
        showingGrid = grid
        if (grid) {
            chromeVisible = true
            topBarView.visibility = View.VISIBLE
        }
        gridScroll.visibility = if (grid) View.VISIBLE else View.GONE
        viewer.visibility = if (grid) View.GONE else View.VISIBLE
        captionText.visibility = if (grid || !chromeVisible) View.GONE else View.VISIBLE
        modeBtn.setImageResource(if (grid) R.drawable.ic_image else R.drawable.ic_grid)
        if (grid) {
            counterText.text = "${images.size} images · Tap to zoom"
            populateGrid()
        } else {
            showImage(currentIndex)
        }
    }

    private fun populateGrid() {
        gridContainer.removeAllViews()
        val cols = 3
        val gap = UiUtils.dp(this, 6f)
        val w = resources.displayMetrics.widthPixels - UiUtils.dp(this, 20f)
        val cellW = (w - gap * (cols - 1)) / cols
        val cellH = (cellW * 1.15f).toInt()

        var idx = 0
        while (idx < images.size) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = gap
                }
            }
            for (c in 0 until cols) {
                val itemIdx = idx + c
                val item = images.getOrNull(itemIdx)
                val lp = LinearLayout.LayoutParams(0, cellH, 1f).apply {
                    if (c < cols - 1) rightMargin = gap
                }
                if (item == null) {
                    row.addView(View(this), lp)
                    continue
                }
                val iv = ImageView(this).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    setBackgroundColor(Color.parseColor("#1D1D1D"))
                    layoutParams = lp
                    tag = item.key
                    setOnClickListener {
                        currentIndex = itemIdx
                        setGridMode(false)
                    }
                }
                row.addView(iv)
                loadThumbAsync(item, iv)
            }
            gridContainer.addView(row)
            idx += cols
        }
    }

    private fun loadThumbAsync(item: BookImageItem, iv: ImageView) {
        synchronized(thumbCache) {
            thumbCache.get(item.key)?.let {
                if (!it.isRecycled) {
                    iv.setImageBitmap(it)
                    return
                }
            }
        }
        app.ioExecutor.execute {
            val bytes = readZipBytes(item.key) ?: return@execute
            val bmp = CoverCache.decodeDownsampledBytes(bytes, 240, 280, lowRam = true) ?: return@execute
            synchronized(thumbCache) { thumbCache.put(item.key, bmp) }
            mainHandler.post {
                if (isFinishing || isDestroyed) return@post
                if (iv.tag == item.key && !bmp.isRecycled) {
                    iv.setImageBitmap(bmp)
                }
            }
        }
    }

    private fun showImage(index: Int) {
        if (images.isEmpty()) return
        val safe = index.coerceIn(0, images.lastIndex)
        currentIndex = safe
        val item = images[safe]
        counterText.text = "${safe + 1} / ${images.size}  ·  ${UiUtils.formatBytes(item.sizeBytes)}"
        captionText.text = "${item.displayName}   (pinch to zoom · swipe to browse)"
        app.ioExecutor.execute {
            val bytes = readZipBytes(item.key) ?: return@execute
            val reqW = resources.displayMetrics.widthPixels.coerceAtLeast(480)
            val reqH = resources.displayMetrics.heightPixels.coerceAtLeast(640)
            val bmp = CoverCache.decodeDownsampledBytes(bytes, reqW, reqH, app.prefs.lowRamMode) ?: return@execute
            mainHandler.post {
                if (isFinishing || isDestroyed) {
                    if (!bmp.isRecycled) bmp.recycle()
                    return@post
                }
                if (currentIndex == safe && !bmp.isRecycled) {
                    viewer.setImageBitmap(bmp)
                } else {
                    bmp.recycle()
                }
            }
        }
    }

    private fun readZipBytes(key: String): ByteArray? {
        val zf = archive ?: return null
        return try {
            zf.readEntryBytesByName(key, 14L * 1024L * 1024L)
        } catch (_: Throwable) {
            null
        }
    }

    private fun isImageName(name: String): Boolean = when (name.substringAfterLast('.', "").lowercase()) {
        "jpg", "jpeg", "png", "webp", "gif", "bmp" -> true
        else -> false
    }

    override fun onDestroy() {
        super.onDestroy()
        mainHandler.removeCallbacksAndMessages(null)
        viewer.release()
        synchronized(thumbCache) { thumbCache.evictAll() }
        try { archive?.close() } catch (_: Throwable) {}
        archive = null
        resolvedFile?.let { f ->
            if (f.absolutePath.startsWith(File(cacheDir, "active_book").absolutePath)) {
                runCatching { f.delete() }
            }
        }
    }

    /** Crisp full-screen pinch-zoom + double-tap + swipe image view (zero external deps). */
    private class ZoomImageView(context: android.content.Context) : View(context) {
        var onSwipeNext: (() -> Unit)? = null
        var onSwipePrev: (() -> Unit)? = null
        var onSingleTap: (() -> Unit)? = null

        private var bitmap: Bitmap? = null
        private var scale = 1f
        private var offsetX = 0f
        private var offsetY = 0f
        private val dst = RectF()
        private val paint = Paint(Paint.FILTER_BITMAP_FLAG)

        private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                scale = (scale * detector.scaleFactor).coerceIn(1f, 4.5f)
                if (scale <= 1.01f) { offsetX = 0f; offsetY = 0f }
                invalidate()
                return true
            }
        })

        private val gestureDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(e: MotionEvent): Boolean {
                scale = if (scale > 1.25f) 1f else 2.5f
                if (scale == 1f) { offsetX = 0f; offsetY = 0f }
                invalidate()
                return true
            }

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                val frac = e.x / width.coerceAtLeast(1)
                when {
                    frac < 0.22f -> onSwipePrev?.invoke()
                    frac > 0.78f -> onSwipeNext?.invoke()
                    else -> onSingleTap?.invoke()
                }
                return true
            }

            override fun onFling(e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float): Boolean {
                if (scale <= 1.05f && abs(velocityX) > abs(velocityY) && abs(velocityX) > 350f) {
                    if (velocityX < 0) onSwipeNext?.invoke() else onSwipePrev?.invoke()
                    return true
                }
                return false
            }

            override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
                if (scale > 1.05f) {
                    offsetX -= distanceX
                    offsetY -= distanceY
                    val maxX = width * (scale - 1f) * 0.55f
                    val maxY = height * (scale - 1f) * 0.55f
                    offsetX = offsetX.coerceIn(-maxX, maxX)
                    offsetY = offsetY.coerceIn(-maxY, maxY)
                    invalidate()
                    return true
                }
                return false
            }
        })

        fun setImageBitmap(bmp: Bitmap) {
            val prev = bitmap
            bitmap = bmp
            scale = 1f
            offsetX = 0f
            offsetY = 0f
            invalidate()
            if (prev != null && prev !== bmp && !prev.isRecycled) prev.recycle()
        }

        override fun onDraw(canvas: Canvas) {
            val bmp = bitmap ?: return
            if (bmp.isRecycled) return
            val bw = bmp.width.toFloat().coerceAtLeast(1f)
            val bh = bmp.height.toFloat().coerceAtLeast(1f)
            val fit = minOf(width / bw, height / bh) * scale
            val dw = bw * fit
            val dh = bh * fit
            val l = (width - dw) / 2f + offsetX
            val t = (height - dh) / 2f + offsetY
            dst.set(l, t, l + dw, t + dh)
            canvas.drawBitmap(bmp, null, dst, paint)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            scaleDetector.onTouchEvent(event)
            gestureDetector.onTouchEvent(event)
            return true
        }

        fun release() {
            bitmap?.recycle()
            bitmap = null
        }
    }

    companion object {
        const val EXTRA_FILE_PATH = "extra_file_path"
        const val EXTRA_FORMAT = "extra_format"
        const val EXTRA_START_KEY = "extra_start_key"
        const val EXTRA_START_GRID = "extra_start_grid"
    }
}
