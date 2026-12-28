package org.paperlight.ereader.ui

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.BatteryManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import org.paperlight.ereader.PaperlightApp
import org.paperlight.ereader.R
import org.paperlight.ereader.data.Book
import org.paperlight.ereader.data.BookFormat
import org.paperlight.ereader.data.BookHighlight
import org.paperlight.ereader.data.BookSource
import org.paperlight.ereader.data.Bookmark
import org.paperlight.ereader.data.BundledFonts
import org.paperlight.ereader.data.EngineMode
import org.paperlight.ereader.data.FontFamilyOption
import org.paperlight.ereader.data.HighlightColor
import org.paperlight.ereader.data.ReadingTheme
import org.paperlight.ereader.parsers.BookParser
import org.paperlight.ereader.parsers.ChapterData
import org.paperlight.ereader.parsers.EpubParser
import org.paperlight.ereader.parsers.HtmlLiteParser
import org.paperlight.ereader.parsers.ParserFactory
import org.paperlight.ereader.reader.CbzReaderView
import org.paperlight.ereader.reader.HighlightTapInfo
import org.paperlight.ereader.reader.PdfReaderView
import org.paperlight.ereader.reader.ReaderEngineView
import org.paperlight.ereader.reader.TextSelectionInfo
import org.paperlight.ereader.reader.WebViewReaderHost
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class ReaderActivity : Activity() {

    private val app by lazy { PaperlightApp.instance }
    private val mainHandler = Handler(Looper.getMainLooper())

    private var book: Book? = null
    private var resolvedBookFile: File? = null
    private var resolvedPdfPfd: ParcelFileDescriptor? = null
    @Volatile
    private var parser: BookParser? = null
    private var currentChapterIdx = 0
    private var currentChapterData: ChapterData? = null
    private var currentCharOffset = 0
    private var currentChapterLen = 1
    private var activeEngineMode = EngineMode.RICH

    private lateinit var root: FrameLayout
    private lateinit var contentHost: FrameLayout
    private var loadingSpinner: ProgressBar? = null
    private var engineView: ReaderEngineView? = null
    private var webViewHost: WebViewReaderHost? = null
    private var pdfView: PdfReaderView? = null
    private var cbzView: CbzReaderView? = null

    private lateinit var progressTrack: FrameLayout
    private lateinit var progressFill: View
    private lateinit var statusStrip: LinearLayout
    private lateinit var statusLeft: TextView
    private lateinit var statusRight: TextView

    private lateinit var topOverlay: LinearLayout
    private lateinit var backBtn: ImageView
    private lateinit var topTitle: TextView
    private lateinit var topEnginePill: TextView
    private var searchBtn: ImageView? = null
    private var ttsBtn: ImageView? = null
    private lateinit var favoriteBtn: ImageView
    private lateinit var bookmarkBtn: ImageView
    private lateinit var settingsBtn: ImageView

    private lateinit var bottomOverlay: LinearLayout
    private lateinit var bottomChapterLabel: TextView
    private lateinit var bottomSeek: SeekBar
    private lateinit var bottomPctLabel: TextView
    private lateinit var actionRow: LinearLayout
    private var autoScrollBtn: ImageView? = null
    private var styleSheet: LinearLayout? = null

    private var hudVisible = false
    private var isUserSeeking = false
    private val saveRunnable = Runnable { persistProgressAsync() }
    private val timeFormat = SimpleDateFormat("HH:mm", Locale.getDefault())
    private var cachedBatteryPct = -1
    private var lastBatteryPollMs = 0L
    private var lastStatusLeft = ""
    private var lastStatusRight = ""
    private var lastGlobalProgress = 0f

    // 2-slot chapter prefetch cache (prev + next) + load sequence token
    private data class PrefetchedChapter(val data: ChapterData, val spanned: CharSequence)
    private val prefetchedChapters = ConcurrentHashMap<Int, PrefetchedChapter>()
    private val chapterLoadSeq = AtomicInteger(0)

    // Built-in offline Text-to-Speech (Read Aloud)
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var ttsSpeaking = false
    private var ttsChunks: List<String> = emptyList()
    private var ttsChunkIdx = 0
    private val ttsContinueRunnable = Runnable {
        if (ttsSpeaking && !isFinishing && !isDestroyed) {
            startSpeakingFromCurrentPosition()
        }
    }
    private var appliedTheme: ReadingTheme? = null
    private var appliedCbzRtl = false
    private var appliedStatusStripPos = 0
    private var bookTypeface: Typeface? = null
    private var bookFontName: String? = null
    private var fontNoticeBanner: LinearLayout? = null
    private var missingFontNotified = false

    // Selection action bar, highlights & active dialog lifecycle tracking
    private var activeSelection: TextSelectionInfo? = null
    private var selectionBar: LinearLayout? = null
    private var activeDialog: Dialog? = null
    private var currentChapterHighlights: List<BookHighlight> = emptyList()
    private var currentChapterHighlightsForIdx: Int = -1
    private var pendingHighlightScrollId: Long? = null
    private val highlightsLoadSeq = AtomicInteger(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val bookId = intent.getLongExtra(EXTRA_BOOK_ID, -1L)
        val loaded = if (bookId > 0L) app.db.getBook(bookId) else null
        if (loaded == null) {
            Toast.makeText(this, "Book entry not found.", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        book = loaded
        currentChapterIdx = loaded.currentChapter.coerceAtLeast(0)
        currentCharOffset = loaded.currentCharOffset.coerceAtLeast(0)
        activeEngineMode = app.prefs.engineMode
        appliedTheme = app.prefs.effectiveTheme(this)
        appliedCbzRtl = app.prefs.cbzRtlMode
        appliedStatusStripPos = app.prefs.statusStripPosition

        buildShell()
        applyWindowFlags()
        showLoading(true)

        // Resolve file/SAF URI off the UI thread so large content:// books never cause an ANR
        app.ioExecutor.execute {
            if (loaded.format == BookFormat.PDF) {
                // Zero-copy direct ParcelFileDescriptor for instant PDF opening!
                val pfd = BookSource.openParcelFileDescriptor(this, loaded.filePath)
                mainHandler.post {
                    if (isFinishing || isDestroyed) {
                        try { pfd?.close() } catch (_: Throwable) {}
                        return@post
                    }
                    if (pfd == null) {
                        Toast.makeText(this, "Original PDF missing or permission revoked. Re-import to relink.", Toast.LENGTH_LONG).show()
                        finish()
                        return@post
                    }
                    resolvedPdfPfd = pfd
                    openBookContent()
                }
            } else if ((loaded.format == BookFormat.EPUB || loaded.format == BookFormat.CBZ) &&
                BookSource.isContentUri(loaded.filePath)
            ) {
                // Zero-copy direct ParcelFileDescriptor for 600 MB+ content:// EPUB/CBZ!
                val directPfd = BookSource.openDirectPfdOrNull(this, loaded.filePath)
                if (directPfd != null) {
                    mainHandler.post {
                        if (isFinishing || isDestroyed) {
                            try { directPfd.close() } catch (_: Throwable) {}
                            return@post
                        }
                        resolvedPdfPfd = directPfd
                        openBookContent()
                    }
                } else {
                    val readable = BookSource.openAsReadableFile(this, loaded.filePath, loaded.format)
                    mainHandler.post {
                        if (isFinishing || isDestroyed) return@post
                        if (readable == null || !readable.exists()) {
                            Toast.makeText(this, "Original file missing or permission revoked. Re-import to relink.", Toast.LENGTH_LONG).show()
                            finish()
                            return@post
                        }
                        resolvedBookFile = readable
                        openBookContent()
                    }
                }
            } else {
                val readable = BookSource.openAsReadableFile(this, loaded.filePath, loaded.format)
                mainHandler.post {
                    if (isFinishing || isDestroyed) return@post
                    if (readable == null || !readable.exists()) {
                        Toast.makeText(this, "Original file missing or permission revoked. Re-import to relink.", Toast.LENGTH_LONG).show()
                        finish()
                        return@post
                    }
                    resolvedBookFile = readable
                    openBookContent()
                }
            }
        }
    }

    private fun applyWindowFlags() {
        val theme = app.prefs.effectiveTheme(this)
        UiUtils.applySystemBars(this, theme)
        UiUtils.applyImmersiveMode(this, app.prefs.immersiveFullscreen && !hudVisible, theme)
        if (app.prefs.keepScreenOn) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        val b = app.prefs.screenBrightness
        if (b in 0.02f..1f) {
            window.attributes = window.attributes.apply { screenBrightness = b }
        }
    }

    private fun showLoading(show: Boolean) {
        if (show) {
            if (loadingSpinner == null) {
                loadingSpinner = ProgressBar(this).apply {
                    isIndeterminate = true
                    indeterminateTintList = ColorStateList.valueOf(app.prefs.effectiveTheme(this@ReaderActivity).accent)
                }
                root.addView(
                    loadingSpinner,
                    FrameLayout.LayoutParams(UiUtils.dp(this, 36f), UiUtils.dp(this, 36f), Gravity.CENTER)
                )
            }
            loadingSpinner?.visibility = View.VISIBLE
        } else {
            loadingSpinner?.visibility = View.GONE
        }
    }

    private fun buildShell() {
        val theme = app.prefs.effectiveTheme(this)
        root = FrameLayout(this).apply { setBackgroundColor(theme.bg) }

        contentHost = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        root.addView(contentHost)

        // Subtle Status Strip (configurable Top or Bottom; never overlaps text)
        val stripAtTop = app.prefs.statusStripPosition == 1
        statusStrip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(
                UiUtils.dp(this@ReaderActivity, 20f),
                if (stripAtTop) UiUtils.dp(this@ReaderActivity, 4f) else 0,
                UiUtils.dp(this@ReaderActivity, 20f),
                if (stripAtTop) 0 else UiUtils.dp(this@ReaderActivity, 6f)
            )
            visibility = if (app.prefs.showStatusStrip) View.VISIBLE else View.GONE
        }
        statusLeft = TextView(this).apply {
            textSize = 10.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(theme.muted)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        statusRight = TextView(this).apply {
            textSize = 10.5f
            setTextColor(theme.muted)
        }
        statusStrip.addView(statusLeft)
        statusStrip.addView(statusRight)
        root.addView(
            statusStrip,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                UiUtils.dp(this, 24f),
                if (stripAtTop) Gravity.TOP else Gravity.BOTTOM
            )
        )

        // Thin 2dp bottom reading progress bar
        progressTrack = FrameLayout(this).apply {
            setBackgroundColor(Color.argb(45, Color.red(theme.divider), Color.green(theme.divider), Color.blue(theme.divider)))
            visibility = if (app.prefs.showProgressBar) View.VISIBLE else View.GONE
        }
        progressFill = View(this).apply {
            setBackgroundColor(theme.accent)
            layoutParams = FrameLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        progressTrack.addView(progressFill)
        root.addView(
            progressTrack,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UiUtils.dp(this, 2f), Gravity.BOTTOM)
        )

        // Top HUD Overlay
        topOverlay = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(theme.surface)
            elevation = UiUtils.dpF(this@ReaderActivity, 6f)
            setPadding(UiUtils.dp(this@ReaderActivity, 6f), UiUtils.dp(this@ReaderActivity, 8f), UiUtils.dp(this@ReaderActivity, 8f), UiUtils.dp(this@ReaderActivity, 8f))
            visibility = View.GONE
        }
        backBtn = UiUtils.iconButton(this, R.drawable.ic_back, theme.text) { finish() }
        topOverlay.addView(backBtn)

        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = UiUtils.dp(this@ReaderActivity, 6f)
            }
        }
        topTitle = TextView(this).apply {
            text = book?.title ?: ""
            textSize = 15f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
            setTextColor(theme.text)
        }
        topEnginePill = TextView(this).apply {
            text = engineBadgeText()
            textSize = 10f
            setTextColor(theme.accent)
        }
        titleCol.addView(topTitle)
        titleCol.addView(topEnginePill)
        topOverlay.addView(titleCol)

        if (isTextFormat()) {
            searchBtn = UiUtils.iconButton(this, R.drawable.ic_search, theme.text) {
                hideHud()
                showSearchDialog()
            }
            topOverlay.addView(searchBtn)

            ttsBtn = UiUtils.iconButton(this, R.drawable.ic_volume, theme.text) {
                toggleReadAloud()
            }
            topOverlay.addView(ttsBtn)
        }
        val initialFav = book?.isFavorite == true
        favoriteBtn = UiUtils.iconButton(
            this,
            if (initialFav) R.drawable.ic_heart else R.drawable.ic_heart_outline,
            if (initialFav) Color.parseColor("#C24A4A") else theme.text
        ) {
            val b = book ?: return@iconButton
            val next = !b.isFavorite
            app.db.setFavorite(b.id, next)
            book = b.copy(isFavorite = next)
            favoriteBtn.setImageResource(if (next) R.drawable.ic_heart else R.drawable.ic_heart_outline)
            favoriteBtn.imageTintList = ColorStateList.valueOf(
                if (next) Color.parseColor("#C24A4A") else app.prefs.effectiveTheme(this).text
            )
            Toast.makeText(this, if (next) "Added to Favorites" else "Removed from Favorites", Toast.LENGTH_SHORT).show()
        }
        topOverlay.addView(favoriteBtn)
        bookmarkBtn = UiUtils.iconButton(this, R.drawable.ic_bookmark_outline, theme.text) {
            toggleOrAddBookmark()
        }
        topOverlay.addView(bookmarkBtn)
        settingsBtn = UiUtils.iconButton(this, R.drawable.ic_settings, theme.text) {
            hideHud()
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        topOverlay.addView(settingsBtn)
        root.addView(
            topOverlay,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP)
        )

        // Bottom HUD Overlay
        bottomOverlay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(theme.surface)
            elevation = UiUtils.dpF(this@ReaderActivity, 6f)
            setPadding(UiUtils.dp(this@ReaderActivity, 16f), UiUtils.dp(this@ReaderActivity, 10f), UiUtils.dp(this@ReaderActivity, 16f), UiUtils.dp(this@ReaderActivity, 10f))
            visibility = View.GONE
        }
        bottomChapterLabel = TextView(this).apply {
            textSize = 12f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(theme.muted)
        }
        bottomOverlay.addView(bottomChapterLabel)

        val seekRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = UiUtils.dp(this@ReaderActivity, 4f)
            }
        }
        bottomSeek = SeekBar(this).apply {
            max = 1000
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser) bottomPctLabel.text = "${p / 10}%"
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {
                    isUserSeeking = true
                }
                override fun onStopTrackingTouch(sb: SeekBar?) {
                    isUserSeeking = false
                    val frac = (sb?.progress ?: 0) / 1000f
                    seekCurrentBook(frac)
                }
            })
        }
        bottomPctLabel = TextView(this).apply {
            textSize = 12f
            setTextColor(theme.text)
            setPadding(UiUtils.dp(this@ReaderActivity, 8f), 0, 0, 0)
        }
        seekRow.addView(bottomSeek)
        seekRow.addView(bottomPctLabel)
        bottomOverlay.addView(seekRow)

        actionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = UiUtils.dp(this@ReaderActivity, 6f)
            }
        }
        rebuildActionRow(theme)
        bottomOverlay.addView(actionRow)

        root.addView(
            bottomOverlay,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM)
        )

        setContentView(root)
        UiUtils.applySystemBarPadding(root)
    }

    private fun rebuildActionRow(theme: ReadingTheme) {
        actionRow.removeAllViews()
        actionRow.addView(hudChip("Contents", R.drawable.ic_toc, theme) {
            hideHud()
            showTocDialog()
        })
        actionRow.addView(hudChip("Bookmarks", R.drawable.ic_bookmark, theme) {
            hideHud()
            if (isTextFormat()) {
                showTocDialog(initialTab = TAB_BOOKMARKS)
            } else {
                showBookmarksDialog()
            }
        })
        if (book?.format == BookFormat.EPUB || book?.format == BookFormat.CBZ) {
            actionRow.addView(hudChip("Images", R.drawable.ic_image, theme) {
                hideHud()
                openImageGallery(startKey = null, startGrid = true)
            })
        }
        if (book?.format == BookFormat.CBZ) {
            val rtlLabel = if (app.prefs.cbzRtlMode) "RTL" else "LTR"
            actionRow.addView(hudChip(rtlLabel, R.drawable.ic_sort, theme) {
                app.prefs.cbzRtlMode = !app.prefs.cbzRtlMode
                rebuildActionRow(app.prefs.effectiveTheme(this))
                Toast.makeText(
                    this,
                    if (app.prefs.cbzRtlMode) "Manga Right-to-Left mode ON" else "Standard Left-to-Right mode ON",
                    Toast.LENGTH_SHORT
                ).show()
            })
        }
        if (isTextFormat()) {
            actionRow.addView(hudChip("Display", R.drawable.ic_text, theme) {
                showStyleSheet()
            })
        }
        val asBtn = UiUtils.iconButton(
            this,
            if (engineView?.isAutoScrolling() == true) R.drawable.ic_pause else R.drawable.ic_play,
            theme.text,
            40f
        ) {
            val ev = engineView ?: return@iconButton
            val next = !ev.isAutoScrolling()
            ev.setAutoScroll(next)
            autoScrollBtn?.setImageResource(if (next) R.drawable.ic_pause else R.drawable.ic_play)
            if (next) {
                hideHud()
                Toast.makeText(this, "Auto-scroll ON (tap center to pause)", Toast.LENGTH_SHORT).show()
            }
        }
        autoScrollBtn = asBtn
        if (isTextFormat() && activeEngineMode != EngineMode.WEBVIEW) {
            actionRow.addView(asBtn)
        }
    }

    /** Instant in-place theme update across the entire ReaderActivity — ZERO Activity recreate()! */
    private fun applyThemeLive() {
        val theme = app.prefs.effectiveTheme(this)
        appliedTheme = theme
        appliedCbzRtl = app.prefs.cbzRtlMode
        applyWindowFlags()
        root.setBackgroundColor(theme.bg)
        loadingSpinner?.indeterminateTintList = ColorStateList.valueOf(theme.accent)
        statusLeft.setTextColor(theme.muted)
        statusRight.setTextColor(theme.muted)
        progressTrack.setBackgroundColor(Color.argb(45, Color.red(theme.divider), Color.green(theme.divider), Color.blue(theme.divider)))
        progressFill.setBackgroundColor(theme.accent)

        topOverlay.setBackgroundColor(theme.surface)
        backBtn.imageTintList = ColorStateList.valueOf(theme.text)
        topTitle.setTextColor(theme.text)
        topEnginePill.setTextColor(theme.accent)
        searchBtn?.imageTintList = ColorStateList.valueOf(theme.text)
        ttsBtn?.imageTintList = ColorStateList.valueOf(if (ttsSpeaking) theme.accent else theme.text)
        favoriteBtn.imageTintList = ColorStateList.valueOf(
            if (book?.isFavorite == true) Color.parseColor("#C24A4A") else theme.text
        )
        bookmarkBtn.imageTintList = ColorStateList.valueOf(theme.text)
        settingsBtn.imageTintList = ColorStateList.valueOf(theme.text)

        bottomOverlay.setBackgroundColor(theme.surface)
        bottomChapterLabel.setTextColor(theme.muted)
        bottomPctLabel.setTextColor(theme.text)
        rebuildActionRow(theme)

        prefetchedChapters.clear()
        when (book?.format) {
            BookFormat.PDF -> pdfView?.applyThemeFilter()
            BookFormat.CBZ -> cbzView?.applyThemeBackground()
            else -> {
                if (activeEngineMode == EngineMode.WEBVIEW) {
                    currentChapterData?.let {
                        val hls = if (currentChapterHighlightsForIdx == currentChapterIdx) currentChapterHighlights else null
                        webViewHost?.renderChapterHtml(it.html, hls)
                    }
                } else {
                    // Re-apply immediately for instant background/text switch, then re-parse accents in background
                    engineView?.applyStyleChanges(preserveReadingPosition = true)
                    currentChapterData?.let { ch ->
                        val seq = chapterLoadSeq.incrementAndGet()
                        val chIdx = currentChapterIdx
                        app.ioExecutor.execute {
                            val sp = parseChapterSpanned(ch)
                            mainHandler.post {
                                if (chapterLoadSeq.get() == seq && !isFinishing && !isDestroyed) {
                                    engineView?.setChapterContent(sp, currentCharOffset, false)
                                    if (currentChapterHighlightsForIdx == chIdx) {
                                        engineView?.setHighlights(currentChapterHighlights)
                                    } else {
                                        loadHighlightsForChapterAsync(chIdx)
                                    }
                                    prefetchAdjacentChapters(chIdx)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun hudChip(label: String, iconRes: Int, theme: ReadingTheme, onClick: () -> Unit): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = UiUtils.rippleBg(Color.TRANSPARENT, Color.argb(30, Color.red(theme.accent), Color.green(theme.accent), Color.blue(theme.accent)), 10f, this@ReaderActivity)
            setPadding(UiUtils.dp(this@ReaderActivity, 10f), UiUtils.dp(this@ReaderActivity, 8f), UiUtils.dp(this@ReaderActivity, 10f), UiUtils.dp(this@ReaderActivity, 8f))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
            addView(ImageView(this@ReaderActivity).apply {
                setImageResource(iconRes)
                imageTintList = ColorStateList.valueOf(theme.text)
                layoutParams = LinearLayout.LayoutParams(UiUtils.dp(this@ReaderActivity, 18f), UiUtils.dp(this@ReaderActivity, 18f))
            })
            addView(TextView(this@ReaderActivity).apply {
                text = " $label"
                textSize = 11.5f
                maxLines = 1
                setTextColor(theme.text)
            })
        }
    }

    private fun isTextFormat(): Boolean {
        val f = book?.format ?: return true
        return f != BookFormat.PDF && f != BookFormat.CBZ
    }

    private fun engineBadgeText(): String {
        val b = book ?: return ""
        return when (b.format) {
            BookFormat.PDF -> "Native PdfRenderer" + if (app.prefs.lowRamMode) " · Low-RAM" else ""
            BookFormat.CBZ -> "Native Image Viewer" + if (app.prefs.cbzRtlMode) " · Manga RTL" else ""
            else -> activeEngineMode.title + if (app.prefs.lowRamMode) " · Low-RAM" else ""
        }
    }

    private fun handleBrightnessDrag(deltaFraction: Float) {
        val cur = if (window.attributes.screenBrightness in 0.02f..1f) window.attributes.screenBrightness else 0.5f
        val next = (cur + deltaFraction).coerceIn(0.03f, 1f)
        window.attributes = window.attributes.apply { screenBrightness = next }
        app.prefs.screenBrightness = next
    }

    private fun openBookContent() {
        val b = book ?: return
        val stripPad = if (app.prefs.showStatusStrip) UiUtils.dp(this, 22f) else UiUtils.dp(this, 4f)

        when (b.format) {
            BookFormat.PDF -> {
                val pfd = resolvedPdfPfd ?: return
                resolvedPdfPfd = null
                val pv = PdfReaderView(this, app.prefs).apply {
                    onCenterTap = { toggleHud() }
                    onBrightnessDrag = { handleBrightnessDrag(it) }
                    onPageChanged = { idx, count ->
                        showLoading(false)
                        currentChapterIdx = idx
                        val pct = if (count > 1) idx.toFloat() / (count - 1) else 1f
                        updateStatus(idx, count, pct, "Page ${idx + 1} / $count", remainingChars = -1)
                        scheduleSave()
                    }
                }
                pdfView = pv
                contentHost.removeAllViews()
                contentHost.addView(pv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                pv.openDescriptor(pfd, b.currentChapter)
            }
            BookFormat.CBZ -> {
                val pfd = resolvedPdfPfd
                val file = resolvedBookFile
                if (pfd == null && file == null) return
                resolvedPdfPfd = null
                val cv = CbzReaderView(this, app.prefs, file).apply {
                    onCenterTap = { toggleHud() }
                    onBrightnessDrag = { handleBrightnessDrag(it) }
                    onPageChanged = { idx, count ->
                        showLoading(false)
                        currentChapterIdx = idx
                        val pct = if (count > 1) idx.toFloat() / (count - 1) else 1f
                        updateStatus(idx, count, pct, "Page ${idx + 1} / $count", remainingChars = -1)
                        scheduleSave()
                    }
                }
                cbzView = cv
                contentHost.removeAllViews()
                contentHost.addView(cv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                if (pfd != null) {
                    cv.openDescriptor(pfd, b.currentChapter)
                } else {
                    cv.open(b.currentChapter)
                }
            }
            else -> {
                val pfd = resolvedPdfPfd
                val file = resolvedBookFile
                if (pfd == null && file == null) return
                resolvedPdfPfd = null
                attachTextEngineView(stripPad)
                app.ioExecutor.execute {
                    var pendingPfd = pfd
                    try {
                        val p = if (pendingPfd != null && b.format == BookFormat.EPUB) {
                            val ep = EpubParser(pendingPfd)
                            try {
                                ep.open()
                                pendingPfd = null // Ownership transferred to EpubParser archive
                                ep
                            } catch (t: Throwable) {
                                runCatching { ep.close() }
                                // Fall back to cached copy if provider FD wasn't seekable
                                runCatching { pendingPfd?.close() }
                                pendingPfd = null
                                val fallback = BookSource.openAsReadableFile(this, b.filePath, b.format)
                                    ?: throw t
                                resolvedBookFile = fallback
                                ParserFactory.create(b.format, fallback).also { it.open() }
                            }
                        } else {
                            val targetFile = file ?: BookSource.openAsReadableFile(this, b.filePath, b.format)
                                ?: throw IllegalStateException("File unavailable")
                            ParserFactory.create(b.format, targetFile).also { it.open() }
                        }
                        if (isFinishing || isDestroyed) {
                            p.close()
                            return@execute
                        }
                        parser = p
                        loadChapterAsync(currentChapterIdx.coerceIn(0, p.chapterCount - 1), currentCharOffset, false)
                        if (b.format == BookFormat.EPUB) {
                            val needsRepair = b.coverPath.isNullOrBlank() || !File(b.coverPath).exists() ||
                                b.chapterCount <= 1 || b.author == "Unknown Author"
                            if (needsRepair) {
                                app.ioExecutor.execute {
                                    if (!isFinishing && !isDestroyed) repairBookMetadataIfMissing(b, p)
                                }
                            }
                            if (app.prefs.useBookEmbeddedFonts || app.prefs.fontFamily == FontFamilyOption.BOOK || app.prefs.notifyMissingFonts) {
                                app.ioExecutor.execute {
                                    if (!isFinishing && !isDestroyed) loadEmbeddedBookFonts(p)
                                }
                            }
                        }
                    } catch (e: Throwable) {
                        runCatching { pendingPfd?.close() }
                        mainHandler.post {
                            showLoading(false)
                            Toast.makeText(this, "Failed to open book: ${e.message}", Toast.LENGTH_LONG).show()
                            finish()
                        }
                    }
                }
            }
        }
    }

    private fun attachTextEngineView(bottomPad: Int) {
        contentHost.removeAllViews()
        webViewHost?.release()
        webViewHost = null
        engineView = null

        if (activeEngineMode == EngineMode.WEBVIEW) {
            val wv = WebViewReaderHost(
                this,
                app.prefs,
                onCenterTap = { toggleHud() },
                onRequestPrevChapter = { goPrevChapter() },
                onRequestNextChapter = { goNextChapter() }
            ).apply {
                onTextSelected = { sel -> handleTextSelected(sel) }
                onSelectionCleared = { dismissSelectionBar() }
                onHighlightTapped = { tap -> handleHighlightTapped(tap) }
            }
            webViewHost = wv
            val stripAtTop = app.prefs.statusStripPosition == 1
            contentHost.addView(
                wv,
                FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT).apply {
                    if (stripAtTop) topMargin = bottomPad else bottomMargin = bottomPad
                }
            )
        } else {
            val ev = ReaderEngineView(this, app.prefs).apply {
                listener = object : ReaderEngineView.Listener {
                    override fun onCenterTap() {
                        dismissSelectionBar()
                        toggleHud()
                    }
                    override fun onPositionChanged(charOffset: Int, chapterCharLength: Int, pageIndex: Int, pageCount: Int) {
                        currentCharOffset = charOffset
                        currentChapterLen = chapterCharLength.coerceAtLeast(1)
                        val p = parser
                        val prog = p?.estimateProgress(currentChapterIdx, charOffset, currentChapterLen) ?: 0f
                        val chTitle = p?.chapterTitle(currentChapterIdx)?.trim().orEmpty()
                        val label = if (chTitle.isNotEmpty()) "$chTitle  ·  ${pageIndex + 1}/$pageCount" else "${pageIndex + 1}/$pageCount"
                        val remChars = (currentChapterLen - charOffset).coerceAtLeast(0)
                        updateStatus(currentChapterIdx, p?.chapterCount ?: 1, prog, label, remainingChars = remChars)
                        scheduleSave()
                    }
                    override fun onRequestNextChapter() = goNextChapter()
                    override fun onRequestPrevChapter() = goPrevChapter(goToEnd = true)
                    override fun onBrightnessDrag(deltaFraction: Float) = handleBrightnessDrag(deltaFraction)
                    override fun onImageLongPress(imageKey: String) {
                        dismissSelectionBar()
                        openImageGallery(startKey = imageKey, startGrid = false)
                    }
                    override fun onTextSelected(selection: TextSelectionInfo) = handleTextSelected(selection)
                    override fun onSelectionCleared() = dismissSelectionBar()
                    override fun onHighlightTapped(tap: HighlightTapInfo) = handleHighlightTapped(tap)
                }
            }
            ev.setBookTypeface(bookTypeface)
            engineView = ev
            val stripAtTop = app.prefs.statusStripPosition == 1
            contentHost.addView(
                ev,
                FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT).apply {
                    if (stripAtTop) topMargin = bottomPad else bottomMargin = bottomPad
                }
            )
        }
        topEnginePill.text = engineBadgeText()
    }

    private fun openImageGallery(startKey: String?, startGrid: Boolean) {
        val b = book ?: return
        val fileRef = resolvedBookFile?.absolutePath ?: b.filePath
        startActivity(Intent(this, ImageGalleryActivity::class.java).apply {
            putExtra(ImageGalleryActivity.EXTRA_FILE_PATH, fileRef)
            putExtra(ImageGalleryActivity.EXTRA_FORMAT, b.format.name)
            if (startKey != null) putExtra(ImageGalleryActivity.EXTRA_START_KEY, startKey)
            putExtra(ImageGalleryActivity.EXTRA_START_GRID, startGrid)
        })
    }

    private fun repairBookMetadataIfMissing(current: Book, p: BookParser) {
        try {
            var newCover = current.coverPath
            if (newCover.isNullOrBlank() || !File(newCover).exists()) {
                val bytes = p.readCoverBytes()
                if (bytes != null && bytes.isNotEmpty()) {
                    val key = "repaired_${current.id}_${current.fileSizeBytes}"
                    newCover = app.coverCache.saveCoverBytes(key, bytes) ?: newCover
                }
            }
            val parsedTitle = p.title?.trim()
            val parsedAuthor = p.author?.trim()
            val newTitle = if (!parsedTitle.isNullOrEmpty() && (current.title.isBlank() || current.title == "Untitled" || current.title == current.sourceKey?.substringBeforeLast('.'))) {
                parsedTitle
            } else current.title
            val newAuthor = if (!parsedAuthor.isNullOrEmpty() && (current.author.isBlank() || current.author == "Unknown Author")) {
                parsedAuthor
            } else current.author
            val newChapters = p.chapterCount.coerceAtLeast(current.chapterCount)

            val changed = newCover != current.coverPath || newTitle != current.title ||
                newAuthor != current.author || newChapters != current.chapterCount
            if (changed) {
                app.db.updateRepairedMetadata(current.id, newTitle, newAuthor, newCover, newChapters)
                mainHandler.post {
                    if (isFinishing || isDestroyed) return@post
                    book = current.copy(
                        title = newTitle,
                        author = newAuthor,
                        coverPath = newCover,
                        chapterCount = newChapters
                    )
                    topTitle.text = newTitle
                }
            }
        } catch (_: Throwable) {
        }
    }

    private fun loadEmbeddedBookFonts(p: BookParser) {
        try {
            val report = p.inspectFonts()
            var loadedTf: Typeface? = null
            var loadedName: String? = null

            if (report.embeddedFonts.isNotEmpty()) {
                // Prefer regular/body font over bold/italic/display/heading variants
                val primary = report.embeddedFonts.firstOrNull { f ->
                    val low = (f.familyName + " " + f.zipPath).lowercase()
                    !low.contains("bold") && !low.contains("italic") && !low.contains("oblique") &&
                        !low.contains("heading") && !low.contains("title") && !low.contains("mono")
                } ?: report.embeddedFonts.first()

                val bytes = p.readFontBytes(primary.zipPath)
                if (bytes != null && bytes.isNotEmpty()) {
                    val fontDir = File(cacheDir, "active_fonts").apply { mkdirs() }
                    val safeName = primary.zipPath.substringAfterLast('/').replace(Regex("[^a-zA-Z0-9._-]"), "_")
                    val outFile = File(fontDir, safeName)
                    FileOutputStream(outFile).use { it.write(bytes) }
                    loadedTf = runCatching { Typeface.createFromFile(outFile) }.getOrNull()
                    if (loadedTf != null) {
                        loadedName = primary.familyName
                    }
                }
            }

            if (loadedTf == null && report.referencedFamilies.isNotEmpty()) {
                for (fam in report.referencedFamilies) {
                    val matched = BundledFonts.matchBundledOption(fam) ?: continue
                    val tf = BundledFonts.getTypeface(this, matched)
                    if (tf != null) {
                        loadedTf = tf
                        loadedName = BundledFonts.displayNameFor(matched)
                        break
                    }
                }
            }

            val missingList = ArrayList<String>()
            missingList.addAll(report.missingFamilies)
            if (loadedTf == null) {
                missingList.addAll(report.unsupportedEmbedded)
            }

            mainHandler.post {
                if (isFinishing || isDestroyed) return@post
                bookTypeface = loadedTf
                bookFontName = loadedName
                if (loadedTf != null) {
                    engineView?.setBookTypeface(loadedTf)
                }
                if (app.prefs.notifyMissingFonts && !missingFontNotified && missingList.isNotEmpty()) {
                    missingFontNotified = true
                    showMissingFontBanner(missingList.distinct())
                }
            }
        } catch (_: Throwable) {
        }
    }

    private fun showMissingFontBanner(missingFonts: List<String>) {
        dismissFontNoticeBanner()
        val theme = app.prefs.effectiveTheme(this)
        val shown = missingFonts.take(3).joinToString(", ")
        val extra = if (missingFonts.size > 3) " +${missingFonts.size - 3} more" else ""
        val banner = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = UiUtils.roundedBg(theme.surface, 12f, this@ReaderActivity, theme.accent, 1.2f)
            elevation = UiUtils.dpF(this@ReaderActivity, 6f)
            setPadding(UiUtils.dp(this@ReaderActivity, 12f), UiUtils.dp(this@ReaderActivity, 9f), UiUtils.dp(this@ReaderActivity, 8f), UiUtils.dp(this@ReaderActivity, 9f))
        }
        val textCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = UiUtils.dp(this@ReaderActivity, 8f)
            }
        }
        textCol.addView(TextView(this).apply {
            text = "Missing book font: $shown$extra"
            textSize = 12f
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setTextColor(theme.text)
        })
        textCol.addView(TextView(this).apply {
            text = "Using fallback font. You can load a custom TTF/OTF."
            textSize = 10.5f
            setTextColor(theme.muted)
        })
        banner.addView(textCol)
        banner.addView(TextView(this).apply {
            text = "Load TTF"
            textSize = 11f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setTextColor(theme.accent)
            background = UiUtils.rippleBg(
                Color.TRANSPARENT,
                Color.argb(28, Color.red(theme.accent), Color.green(theme.accent), Color.blue(theme.accent)),
                7f,
                this@ReaderActivity,
                theme.accent
            )
            setPadding(UiUtils.dp(this@ReaderActivity, 8f), UiUtils.dp(this@ReaderActivity, 5f), UiUtils.dp(this@ReaderActivity, 8f), UiUtils.dp(this@ReaderActivity, 5f))
            setOnClickListener {
                dismissFontNoticeBanner()
                pickCustomFont()
            }
        })
        banner.addView(UiUtils.iconButton(this, R.drawable.ic_close, theme.muted, 30f) {
            dismissFontNoticeBanner()
        })
        val lp = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP).apply {
            val m = UiUtils.dp(this@ReaderActivity, 12f)
            setMargins(m, UiUtils.dp(this@ReaderActivity, 28f), m, 0)
        }
        fontNoticeBanner = banner
        root.addView(banner, lp)
        mainHandler.postDelayed({ dismissFontNoticeBanner() }, 8500L)
    }

    private fun dismissFontNoticeBanner() {
        val b = fontNoticeBanner ?: return
        root.removeView(b)
        fontNoticeBanner = null
    }

    private fun loadChapterAsync(
        index: Int,
        charOffset: Int,
        goToLastPage: Boolean,
        highlightQuery: String? = null,
        continueTts: Boolean = false,
        initialFraction: Float? = null
    ) {
        val p = parser ?: return
        val safeIdx = index.coerceIn(0, (p.chapterCount - 1).coerceAtLeast(0))
        val seq = chapterLoadSeq.incrementAndGet()
        clearActiveSelection()

        // Instant 0ms chapter turn if the chapter was already prefetched!
        val cached = if (activeEngineMode != EngineMode.WEBVIEW) prefetchedChapters.remove(safeIdx) else null
        if (cached != null) {
            showLoading(false)
            currentChapterIdx = safeIdx
            currentChapterData = cached.data
            currentChapterHighlights = emptyList()
            currentChapterHighlightsForIdx = -1
            val resolvedOffset = if (initialFraction != null && !goToLastPage) {
                (cached.spanned.length * initialFraction.coerceIn(0f, 1f)).toInt()
            } else charOffset
            engineView?.setChapterContent(cached.spanned, resolvedOffset, goToLastPage, highlightQuery)
            loadHighlightsForChapterAsync(safeIdx)
            prefetchAdjacentChapters(safeIdx)
            if (continueTts && ttsSpeaking) {
                mainHandler.removeCallbacks(ttsContinueRunnable)
                mainHandler.postDelayed(ttsContinueRunnable, 250L)
            }
            return
        }

        app.ioExecutor.execute {
            val ch = p.readChapter(safeIdx)
            val spanned = if (activeEngineMode != EngineMode.WEBVIEW) parseChapterSpanned(ch) else null
            val bId = book?.id ?: -1L
            val initialHighlights = if (bId > 0L) {
                runCatching { app.db.getHighlightsForChapter(bId, safeIdx) }.getOrDefault(emptyList())
            } else emptyList()

            mainHandler.post {
                if (chapterLoadSeq.get() != seq || isFinishing || isDestroyed) return@post
                showLoading(false)
                currentChapterIdx = safeIdx
                currentChapterData = ch
                currentChapterHighlights = initialHighlights
                currentChapterHighlightsForIdx = safeIdx
                val scrollTarget = pendingHighlightScrollId
                pendingHighlightScrollId = null
                if (activeEngineMode == EngineMode.WEBVIEW) {
                    webViewHost?.renderChapterHtml(ch.html, initialHighlights)
                    if (scrollTarget != null) {
                        mainHandler.postDelayed({
                            if (!isFinishing && !isDestroyed && currentChapterIdx == safeIdx) {
                                webViewHost?.scrollToHighlight(scrollTarget)
                            }
                        }, 180L)
                    }
                    val prog = p.estimateProgress(safeIdx, 0, 1)
                    val chTitle = ch.title.trim()
                    val label = if (chTitle.isNotEmpty()) "$chTitle  ·  Ch ${safeIdx + 1}/${p.chapterCount}" else "Ch ${safeIdx + 1}/${p.chapterCount}"
                    updateStatus(safeIdx, p.chapterCount, prog, label, remainingChars = -1)
                    scheduleSave()
                } else if (spanned != null) {
                    val resolvedOffset = if (initialFraction != null && !goToLastPage) {
                        (spanned.length * initialFraction.coerceIn(0f, 1f)).toInt()
                    } else charOffset
                    engineView?.setChapterContent(spanned, resolvedOffset, goToLastPage, highlightQuery)
                    engineView?.setHighlights(initialHighlights)
                    if (scrollTarget != null) {
                        engineView?.scrollToHighlight(scrollTarget)
                    }
                    prefetchAdjacentChapters(safeIdx)
                    if (continueTts && ttsSpeaking) {
                        mainHandler.removeCallbacks(ttsContinueRunnable)
                        mainHandler.postDelayed(ttsContinueRunnable, 250L)
                    }
                }
            }
        }
    }

    private fun parseChapterSpanned(ch: ChapterData): CharSequence {
        val theme = app.prefs.effectiveTheme(this)
        val dm = resources.displayMetrics
        val maxImgW = (dm.widthPixels - UiUtils.dp(this, app.prefs.marginHorizontalDp * 2f)).coerceAtLeast(240)
        val usableH = engineView?.height?.takeIf { it > 0 }
            ?: (dm.heightPixels - UiUtils.dp(this, 68f))
        val maxImgH = (usableH - UiUtils.dp(this, app.prefs.marginVerticalDp * 2f + 16f)).coerceAtLeast(280)
        return HtmlLiteParser.parse(
            ch.html,
            HtmlLiteParser.ParseOptions(
                paragraphSpacingPx = UiUtils.dp(this, app.prefs.paragraphSpacingDp.toFloat()),
                firstLineIndentPx = if (app.prefs.firstLineIndent) UiUtils.dp(this, 24f) else 0,
                accentColor = theme.accent,
                dividerColor = theme.divider,
                mutedColor = theme.muted,
                maxImageWidthPx = maxImgW,
                lowRam = app.prefs.lowRamMode,
                resourceLoader = ch.resourceLoader,
                imageKeyResolver = ch.imageKeyResolver,
                maxImageHeightPx = maxImgH,
                lineSpacingMult = app.prefs.lineSpacingMult
            )
        )
    }

    private fun prefetchAdjacentChapters(centerIdx: Int) {
        val p = parser ?: return
        if (activeEngineMode == EngineMode.WEBVIEW) return
        val lowRam = app.prefs.lowRamMode
        // Even on 2 GB RAM devices, keep 1 tiny text-only slot for the next chapter (~50 KB RAM, zero bitmaps)
        // so turning chapters feels instant instead of stalling on ZIP/parse overhead.
        val targets = if (lowRam) listOf(centerIdx + 1) else listOf(centerIdx + 1, centerIdx - 1)
        val keep = targets.toSet()
        prefetchedChapters.keys.removeAll { it !in keep }

        val maxHtmlLen = if (lowRam) 64_000 else 180_000
        for (idx in targets) {
            if (idx !in 0 until p.chapterCount || prefetchedChapters.containsKey(idx)) continue
            app.ioExecutor.execute {
                try {
                    val ch = p.readChapter(idx)
                    if (ch.html.length <= maxHtmlLen) {
                        // In low-RAM mode, skip chapters that embed inline images to avoid caching bitmaps
                        if (lowRam && (ch.html.contains("<img", ignoreCase = true) || ch.html.contains("<image", ignoreCase = true))) {
                            return@execute
                        }
                        val sp = parseChapterSpanned(ch)
                        prefetchedChapters[idx] = PrefetchedChapter(ch, sp)
                    }
                } catch (_: Throwable) {}
            }
        }
    }

    private fun goNextChapter(continueTts: Boolean = false) {
        val p = parser ?: return
        if (currentChapterIdx < p.chapterCount - 1) {
            loadChapterAsync(currentChapterIdx + 1, 0, false, continueTts = continueTts)
        } else {
            if (ttsSpeaking) stopReadAloud()
            Toast.makeText(this, "End of book", Toast.LENGTH_SHORT).show()
        }
    }

    private fun goPrevChapter(goToEnd: Boolean = false) {
        val p = parser ?: return
        if (currentChapterIdx > 0) {
            loadChapterAsync(currentChapterIdx - 1, 0, goToEnd)
        } else {
            Toast.makeText(this, "Start of book", Toast.LENGTH_SHORT).show()
        }
    }

    private fun seekCurrentBook(frac: Float) {
        val b = book ?: return
        clearActiveSelection()
        val f = frac.coerceIn(0f, 1f)
        when (b.format) {
            BookFormat.PDF -> pdfView?.let { it.goToPage(kotlin.math.round(f * (it.pageCount - 1)).toInt()) }
            BookFormat.CBZ -> cbzView?.let { it.goToPage(kotlin.math.round(f * (it.pageCount - 1)).toInt()) }
            else -> {
                val p = parser ?: return
                if (p.chapterCount <= 1) {
                    engineView?.seekToFraction(f)
                } else {
                    val (targetCh, inChapterFrac) = p.seekPositionForProgress(f)
                    if (targetCh == currentChapterIdx && activeEngineMode != EngineMode.WEBVIEW) {
                        engineView?.seekToFraction(inChapterFrac)
                    } else {
                        loadChapterAsync(
                            targetCh,
                            0,
                            goToLastPage = inChapterFrac >= 0.999f,
                            initialFraction = inChapterFrac
                        )
                    }
                }
            }
        }
    }

    private fun updateStatus(chIdx: Int, chCount: Int, globalProgress: Float, leftText: String, remainingChars: Int) {
        lastGlobalProgress = globalProgress.coerceIn(0f, 1f)
        val pct = (lastGlobalProgress * 100f).toInt().coerceIn(0, 100)

        // Update thin reading progress bar width
        if (app.prefs.showProgressBar) {
            val totalW = progressTrack.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
            val targetW = (totalW * lastGlobalProgress).toInt().coerceIn(0, totalW)
            val lp = progressFill.layoutParams
            if (lp.width != targetW) {
                lp.width = targetW
                progressFill.layoutParams = lp
            }
        }

        if (leftText != lastStatusLeft) {
            lastStatusLeft = leftText
            statusLeft.text = leftText
        }
        val rightText = buildString(36) {
            append(pct).append('%')
            if (app.prefs.showTimeRemaining && remainingChars >= 0) {
                val mins = ((remainingChars / 1150f) + 0.5f).toInt().coerceAtLeast(1)
                append(" · ~").append(mins).append("m")
            }
            if (app.prefs.showClock) append(" · ").append(timeFormat.format(Date()))
            if (app.prefs.showBattery) {
                val batt = getBatteryPercent()
                if (batt >= 0) append(" · ").append(batt).append('%')
            }
        }
        if (rightText != lastStatusRight) {
            lastStatusRight = rightText
            statusRight.text = rightText
        }
        if (hudVisible) {
            bottomChapterLabel.text = leftText
            if (!isUserSeeking) {
                bottomSeek.progress = (lastGlobalProgress * 1000f).toInt().coerceIn(0, 1000)
                bottomPctLabel.text = "$pct%"
            }
        }
    }

    private fun getBatteryPercent(): Int {
        val now = android.os.SystemClock.elapsedRealtime()
        if (cachedBatteryPct >= 0 && now - lastBatteryPollMs < 60_000L) return cachedBatteryPct
        lastBatteryPollMs = now
        return try {
            val i = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return cachedBatteryPct
            val lvl = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val sc = i.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
            if (lvl >= 0 && sc > 0) {
                cachedBatteryPct = (lvl * 100) / sc
            }
            cachedBatteryPct
        } catch (_: Throwable) {
            cachedBatteryPct
        }
    }

    private fun toggleHud() {
        if (selectionBar != null) {
            clearActiveSelection()
            return
        }
        if (styleSheet != null) {
            dismissStyleSheet()
            return
        }
        hudVisible = !hudVisible
        val theme = app.prefs.effectiveTheme(this)
        UiUtils.applyImmersiveMode(this, app.prefs.immersiveFullscreen && !hudVisible, theme)

        if (hudVisible) {
            bottomChapterLabel.text = lastStatusLeft
            val p = parser
            val prog = if (book?.format == BookFormat.PDF || book?.format == BookFormat.CBZ) {
                val cnt = (if (book?.format == BookFormat.PDF) pdfView?.pageCount else cbzView?.pageCount) ?: 1
                if (cnt > 1) currentChapterIdx.toFloat() / (cnt - 1) else 1f
            } else p?.estimateProgress(currentChapterIdx, currentCharOffset, currentChapterLen) ?: 0f
            bottomSeek.progress = (prog * 1000f).toInt().coerceIn(0, 1000)
            bottomPctLabel.text = "${(prog * 100f).toInt().coerceIn(0, 100)}%"
            showOverlayAnimated(topOverlay, fromTop = true)
            showOverlayAnimated(bottomOverlay, fromTop = false)
        } else {
            hideOverlayAnimated(topOverlay, toTop = true)
            hideOverlayAnimated(bottomOverlay, toTop = false)
        }
    }

    private fun showOverlayAnimated(v: View, fromTop: Boolean) {
        v.animate().cancel()
        v.visibility = View.VISIBLE
        if (app.prefs.lowRamMode) {
            v.alpha = 1f
            v.translationY = 0f
            return
        }
        v.alpha = 0f
        v.translationY = if (fromTop) -UiUtils.dpF(this, 18f) else UiUtils.dpF(this, 18f)
        v.animate().alpha(1f).translationY(0f).setDuration(140L).start()
    }

    private fun hideOverlayAnimated(v: View, toTop: Boolean) {
        v.animate().cancel()
        if (app.prefs.lowRamMode) {
            v.visibility = View.GONE
            return
        }
        val targetY = if (toTop) -UiUtils.dpF(this, 14f) else UiUtils.dpF(this, 14f)
        v.animate().alpha(0f).translationY(targetY).setDuration(120L).withEndAction {
            if (!hudVisible) v.visibility = View.GONE
        }.start()
    }

    private fun hideHud() {
        dismissStyleSheet()
        dismissSelectionBar()
        hudVisible = false
        topOverlay.animate().cancel()
        bottomOverlay.animate().cancel()
        topOverlay.visibility = View.GONE
        bottomOverlay.visibility = View.GONE
        UiUtils.applyImmersiveMode(this, app.prefs.immersiveFullscreen, app.prefs.effectiveTheme(this))
    }

    private fun scheduleSave() {
        mainHandler.removeCallbacks(saveRunnable)
        mainHandler.postDelayed(saveRunnable, 350L)
    }

    private fun persistProgressAsync() {
        val b = book ?: return
        val chIdx = currentChapterIdx
        val charOff = currentCharOffset
        val progress = when (b.format) {
            BookFormat.PDF -> {
                val cnt = (pdfView?.pageCount ?: 1).coerceAtLeast(1)
                if (cnt > 1) chIdx.toFloat() / (cnt - 1) else 1f
            }
            BookFormat.CBZ -> {
                val cnt = (cbzView?.pageCount ?: 1).coerceAtLeast(1)
                if (cnt > 1) chIdx.toFloat() / (cnt - 1) else 1f
            }
            else -> parser?.estimateProgress(chIdx, charOff, currentChapterLen) ?: b.progress
        }
        val chCount = when (b.format) {
            BookFormat.PDF -> pdfView?.pageCount ?: 1
            BookFormat.CBZ -> cbzView?.pageCount ?: 1
            else -> parser?.chapterCount ?: b.chapterCount
        }
        app.ioExecutor.execute {
            runCatching { app.db.updateProgress(b.id, chIdx, charOff, progress, chCount) }
        }
    }

    // --- OFFLINE TEXT-TO-SPEECH (READ ALOUD) ---
    private fun toggleReadAloud() {
        if (ttsSpeaking) {
            stopReadAloud()
            Toast.makeText(this, "Read Aloud paused", Toast.LENGTH_SHORT).show()
            return
        }
        if (tts == null) {
            tts = TextToSpeech(this) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    ttsReady = true
                    tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) {}
                        override fun onDone(utteranceId: String?) {
                            mainHandler.post {
                                if (!ttsSpeaking || isFinishing || isDestroyed) return@post
                                ttsChunkIdx++
                                if (ttsChunkIdx < ttsChunks.size) {
                                    speakCurrentChunk()
                                } else {
                                    goNextChapter(continueTts = true)
                                }
                            }
                        }
                        @Deprecated("Deprecated in Java")
                        override fun onError(utteranceId: String?) {
                            mainHandler.post { stopReadAloud() }
                        }
                        override fun onError(utteranceId: String?, errorCode: Int) {
                            mainHandler.post { stopReadAloud() }
                        }
                    })
                    mainHandler.post {
                        if (!isFinishing && !isDestroyed) startSpeakingFromCurrentPosition()
                    }
                } else {
                    mainHandler.post {
                        ttsReady = false
                        runCatching { tts?.shutdown() }
                        tts = null
                        Toast.makeText(this, "Text-to-Speech engine not available on this device.", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        } else if (ttsReady) {
            startSpeakingFromCurrentPosition()
        }
    }

    private fun startSpeakingFromCurrentPosition() {
        val raw = engineView?.getPlainTextFromCurrentPosition()
            ?: currentChapterData?.let { HtmlLiteParser.stripToPlainText(it.html) }
            ?: ""
        if (raw.isBlank()) {
            Toast.makeText(this, "No text to read in this chapter.", Toast.LENGTH_SHORT).show()
            return
        }
        ttsChunks = splitTtsChunks(raw, 900)
        ttsChunkIdx = 0
        ttsSpeaking = true
        tts?.setSpeechRate(app.prefs.ttsSpeed)
        ttsBtn?.imageTintList = ColorStateList.valueOf(app.prefs.effectiveTheme(this).accent)
        hideHud()
        Toast.makeText(this, "Read Aloud started (${String.format("%.2f×", app.prefs.ttsSpeed)})", Toast.LENGTH_SHORT).show()
        speakCurrentChunk()
    }

    private fun speakCurrentChunk() {
        val chunk = ttsChunks.getOrNull(ttsChunkIdx) ?: return
        tts?.speak(chunk, TextToSpeech.QUEUE_FLUSH, null, "pl_tts_$ttsChunkIdx")
    }

    private fun stopReadAloud() {
        ttsSpeaking = false
        mainHandler.removeCallbacks(ttsContinueRunnable)
        tts?.stop()
        ttsBtn?.imageTintList = ColorStateList.valueOf(app.prefs.effectiveTheme(this).text)
    }

    private fun splitTtsChunks(text: String, maxLen: Int): List<String> {
        val out = ArrayList<String>()
        var i = 0
        val n = text.length
        while (i < n) {
            val end = (i + maxLen).coerceAtMost(n)
            if (end == n) {
                out.add(text.substring(i, end).trim())
                break
            }
            var split = text.lastIndexOf('.', end)
            if (split <= i + maxLen / 3) split = text.lastIndexOf('\n', end)
            if (split <= i + maxLen / 3) split = text.lastIndexOf(' ', end)
            val cut = if (split > i) split + 1 else end
            val part = text.substring(i, cut).trim()
            if (part.isNotEmpty()) out.add(part)
            i = cut
        }
        return out
    }

    private fun toggleOrAddBookmark() {
        val b = book ?: return
        val label = when (b.format) {
            BookFormat.PDF, BookFormat.CBZ -> "Page ${currentChapterIdx + 1}"
            else -> {
                val chTitle = parser?.chapterTitle(currentChapterIdx)?.trim().orEmpty()
                val pct = (lastGlobalProgress * 100f).toInt()
                if (chTitle.isNotEmpty()) "$chTitle · $pct%" else "Bookmark · $pct%"
            }
        }
        app.db.addBookmark(Bookmark(bookId = b.id, chapterIndex = currentChapterIdx, charOffset = currentCharOffset, label = label))
        bookmarkBtn.setImageResource(R.drawable.ic_bookmark)
        mainHandler.postDelayed({ bookmarkBtn.setImageResource(R.drawable.ic_bookmark_outline) }, 1200L)
        Toast.makeText(this, "Bookmark saved", Toast.LENGTH_SHORT).show()
    }

    private fun showTocDialog(initialTab: Int = TAB_CHAPTERS) {
        val b = book ?: return
        val theme = app.prefs.effectiveTheme(this)
        if (b.format == BookFormat.PDF || b.format == BookFormat.CBZ) {
            val total = if (b.format == BookFormat.PDF) (pdfView?.pageCount ?: 1) else (cbzView?.pageCount ?: 1)
            val pct = if (total > 1) ((currentChapterIdx.toFloat() / (total - 1)) * 100f).toInt().coerceIn(0, 100) else 100
            val et = EditText(this).apply {
                hint = "1 – $total"
                inputType = android.text.InputType.TYPE_CLASS_NUMBER
                setText("${currentChapterIdx + 1}")
                setTextColor(theme.text)
                setHintTextColor(theme.muted)
                backgroundTintList = ColorStateList.valueOf(theme.accent)
            }
            val dlg = UiUtils.themedDialog(this, theme)
                .setTitle("Go to Page (1–$total)")
                .setMessage("Currently at Page ${currentChapterIdx + 1} of $total  ·  $pct%")
                .setView(et)
                .setPositiveButton("Go") { _, _ ->
                    val target = (et.text.toString().toIntOrNull() ?: 1) - 1
                    if (b.format == BookFormat.PDF) pdfView?.goToPage(target) else cbzView?.goToPage(target)
                }
                .setNegativeButton("Cancel", null)
                .create()
            trackDialog(dlg).show()
            return
        }
        val p = parser ?: return
        val totalChapters = p.chapterCount.coerceAtLeast(1)
        val toc = p.toc

        // Preserve every original TOC title (including the novel's own chapter numbers) untouched
        val displayItems = if (toc.isNotEmpty()) {
            toc
        } else {
            (0 until totalChapters).map { idx ->
                org.paperlight.ereader.data.TocItem(title = p.chapterTitle(idx), chapterIndex = idx, level = 0)
            }
        }

        // Find the active TOC entry matching the user's current chronological chapter
        var activeTocPos = displayItems.indexOfLast { it.chapterIndex <= currentChapterIdx }
        if (activeTocPos < 0) activeTocPos = 0

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(theme.surface)
        }

        // Top Header with "Jump #" quick chronological jump (shown on Chapters tab)
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(
                UiUtils.dp(this@ReaderActivity, 18f),
                UiUtils.dp(this@ReaderActivity, 14f),
                UiUtils.dp(this@ReaderActivity, 14f),
                UiUtils.dp(this@ReaderActivity, 10f)
            )
        }
        val headerTitle = TextView(this).apply {
            text = "Contents"
            textSize = 18f
            typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
            setTextColor(theme.text)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        header.addView(headerTitle)
        val headerActionBtn = TextView(this).apply {
            text = "Jump #"
            textSize = 12f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setTextColor(theme.accent)
            background = UiUtils.rippleBg(
                Color.TRANSPARENT,
                Color.argb(30, Color.red(theme.accent), Color.green(theme.accent), Color.blue(theme.accent)),
                8f,
                this@ReaderActivity,
                theme.accent
            )
            setPadding(UiUtils.dp(this@ReaderActivity, 10f), UiUtils.dp(this@ReaderActivity, 5f), UiUtils.dp(this@ReaderActivity, 10f), UiUtils.dp(this@ReaderActivity, 5f))
        }
        header.addView(headerActionBtn)
        container.addView(header)

        // Subtle segmented tab row: Chapters | Highlights | Bookmarks
        val tabRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(
                UiUtils.dp(this@ReaderActivity, 14f),
                0,
                UiUtils.dp(this@ReaderActivity, 14f),
                UiUtils.dp(this@ReaderActivity, 10f)
            )
        }
        val tabChapters = makeDialogTab("Chapters", theme)
        val tabHighlights = makeDialogTab("Highlights", theme)
        val tabBookmarks = makeDialogTab("Bookmarks", theme)
        tabRow.addView(tabChapters)
        tabRow.addView(tabHighlights)
        tabRow.addView(tabBookmarks)
        container.addView(tabRow)

        // Top hairline divider
        container.addView(View(this).apply {
            setBackgroundColor(theme.divider)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UiUtils.dp(this@ReaderActivity, 1f))
        })

        // Content host (capped height so bottom footer is always visible)
        val listHeight = (resources.displayMetrics.heightPixels * 0.54f).toInt().coerceAtLeast(UiUtils.dp(this, 240f))
        val bodyHost = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, listHeight)
        }
        container.addView(bodyHost)

        // Bottom hairline divider
        container.addView(View(this).apply {
            setBackgroundColor(theme.divider)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UiUtils.dp(this@ReaderActivity, 1f))
        })

        val footer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(theme.bg)
            setPadding(
                UiUtils.dp(this@ReaderActivity, 18f),
                UiUtils.dp(this@ReaderActivity, 12f),
                UiUtils.dp(this@ReaderActivity, 18f),
                UiUtils.dp(this@ReaderActivity, 12f)
            )
        }
        val footerLeft = TextView(this).apply {
            textSize = 13f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setTextColor(theme.accent)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val footerRight = TextView(this).apply {
            textSize = 12.5f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setTextColor(theme.muted)
        }
        footer.addView(footerLeft)
        footer.addView(footerRight)
        container.addView(footer)

        val dialog: AlertDialog = UiUtils.themedDialog(this, theme)
            .setView(container)
            .create()

        var bookHighlights: List<BookHighlight> = emptyList()
        var highlightsLoaded = false
        var bookBookmarks: List<Bookmark> = emptyList()
        var activeTab = initialTab

        fun styleTabs() {
            val entries = listOf(TAB_CHAPTERS to tabChapters, TAB_HIGHLIGHTS to tabHighlights, TAB_BOOKMARKS to tabBookmarks)
            for ((idx, tv) in entries) {
                val sel = idx == activeTab
                tv.setTextColor(if (sel) Color.WHITE else theme.text)
                tv.background = UiUtils.roundedBg(
                    if (sel) theme.accent else theme.bg,
                    8f,
                    this@ReaderActivity,
                    if (sel) 0 else theme.divider,
                    1f
                )
            }
        }

        fun makeEmptyView(msg: String): TextView = TextView(this).apply {
            text = msg
            textSize = 13.5f
            gravity = Gravity.CENTER
            setTextColor(theme.muted)
            setPadding(UiUtils.dp(this@ReaderActivity, 28f), UiUtils.dp(this@ReaderActivity, 24f), UiUtils.dp(this@ReaderActivity, 28f), UiUtils.dp(this@ReaderActivity, 24f))
        }

        fun renderChaptersTab() {
            activeTab = TAB_CHAPTERS
            styleTabs()
            headerTitle.text = "Contents"
            headerActionBtn.visibility = View.VISIBLE
            headerActionBtn.text = "Jump #"
            headerActionBtn.setOnClickListener {
                dialog.dismiss()
                showJumpToChapterDialog(displayItems, activeTocPos)
            }
            val displayTotal = displayItems.size.coerceAtLeast(1)
            val displayCurrent = (activeTocPos + 1).coerceIn(1, displayTotal)
            val displayPct = ((displayCurrent.toFloat() / displayTotal.toFloat()) * 100f).toInt().coerceIn(0, 100)
            footerLeft.text = "Chapter $displayCurrent of $displayTotal"
            footerRight.text = "$displayPct%"
            footerRight.visibility = View.VISIBLE
            footerRight.setOnClickListener(null)

            bodyHost.removeAllViews()
            val listView = ListView(this).apply { dividerHeight = 0 }
            val adapter = object : ArrayAdapter<org.paperlight.ereader.data.TocItem>(this, 0, displayItems) {
                override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                    val tv = (convertView as? TextView) ?: TextView(this@ReaderActivity).apply {
                        textSize = 14f
                        maxLines = 2
                        ellipsize = TextUtils.TruncateAt.END
                    }
                    val item = displayItems[position]
                    val isCurrent = position == activeTocPos
                    val indent = UiUtils.dp(this@ReaderActivity, 18f + item.level.coerceAtMost(3) * 14f)
                    tv.setPadding(indent, UiUtils.dp(this@ReaderActivity, 11f), UiUtils.dp(this@ReaderActivity, 18f), UiUtils.dp(this@ReaderActivity, 11f))
                    tv.text = item.title
                    tv.setTextColor(if (isCurrent) theme.accent else theme.text)
                    tv.typeface = Typeface.create(Typeface.SANS_SERIF, if (isCurrent) Typeface.BOLD else Typeface.NORMAL)
                    tv.setBackgroundColor(
                        if (isCurrent) Color.argb(24, Color.red(theme.accent), Color.green(theme.accent), Color.blue(theme.accent))
                        else Color.TRANSPARENT
                    )
                    return tv
                }
            }
            listView.adapter = adapter
            listView.setOnItemClickListener { _, _, position, _ ->
                dialog.dismiss()
                loadChapterAsync(displayItems[position].chapterIndex, 0, false)
            }
            bodyHost.addView(listView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            listView.post {
                listView.setSelection((activeTocPos - 3).coerceAtLeast(0))
            }
        }

        fun renderHighlightsTab() {
            activeTab = TAB_HIGHLIGHTS
            styleTabs()
            headerTitle.text = "Highlights"
            headerActionBtn.visibility = View.GONE
            footerRight.setOnClickListener(null)

            bodyHost.removeAllViews()
            if (!highlightsLoaded) {
                footerLeft.text = "Loading…"
                footerRight.text = ""
                bodyHost.addView(makeEmptyView("Loading highlights…"))
                app.ioExecutor.execute {
                    val loaded = runCatching { app.db.getHighlightsForBook(b.id) }.getOrDefault(emptyList())
                    mainHandler.post {
                        if (!dialog.isShowing || isFinishing || isDestroyed) return@post
                        bookHighlights = loaded
                        highlightsLoaded = true
                        tabHighlights.text = if (loaded.isNotEmpty()) "Highlights (${loaded.size})" else "Highlights"
                        if (activeTab == TAB_HIGHLIGHTS) renderHighlightsTab()
                    }
                }
                return
            }

            tabHighlights.text = if (bookHighlights.isNotEmpty()) "Highlights (${bookHighlights.size})" else "Highlights"
            footerLeft.text = if (bookHighlights.size == 1) "1 highlight" else "${bookHighlights.size} highlights"
            footerRight.text = ""

            if (bookHighlights.isEmpty()) {
                bodyHost.addView(makeEmptyView("No highlights yet.\n\nLong-press any text while reading to highlight, copy, or look up words."))
                return
            }

            val items = bookHighlights.toMutableList()
            val listView = ListView(this).apply {
                divider = null
                dividerHeight = 0
            }
            val adapter = object : ArrayAdapter<BookHighlight>(this, 0, items) {
                override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                    val row = (convertView as? LinearLayout) ?: LinearLayout(this@ReaderActivity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.TOP
                        setPadding(
                            UiUtils.dp(this@ReaderActivity, 16f),
                            UiUtils.dp(this@ReaderActivity, 11f),
                            UiUtils.dp(this@ReaderActivity, 8f),
                            UiUtils.dp(this@ReaderActivity, 11f)
                        )
                    }
                    row.removeAllViews()
                    val hl = items[position]
                    val hlColor = HighlightColor.fromKey(hl.colorKey)
                    val dotColor = parseHexSafe(hlColor.colorHex, theme.accent)

                    val dot = View(this@ReaderActivity).apply {
                        background = GradientDrawable().apply {
                            shape = GradientDrawable.OVAL
                            setColor(dotColor)
                            setStroke(UiUtils.dp(this@ReaderActivity, 1f), theme.divider)
                        }
                        layoutParams = LinearLayout.LayoutParams(
                            UiUtils.dp(this@ReaderActivity, 12f),
                            UiUtils.dp(this@ReaderActivity, 12f)
                        ).apply {
                            topMargin = UiUtils.dp(this@ReaderActivity, 5f)
                            rightMargin = UiUtils.dp(this@ReaderActivity, 12f)
                        }
                    }
                    row.addView(dot)

                    val col = LinearLayout(this@ReaderActivity).apply {
                        orientation = LinearLayout.VERTICAL
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    }
                    col.addView(TextView(this@ReaderActivity).apply {
                        text = hl.quoteText
                        textSize = 13.5f
                        maxLines = 3
                        ellipsize = TextUtils.TruncateAt.END
                        typeface = Typeface.create(Typeface.SERIF, Typeface.NORMAL)
                        setTextColor(theme.text)
                    })
                    val noteText = hl.note?.trim().orEmpty()
                    if (noteText.isNotEmpty()) {
                        col.addView(TextView(this@ReaderActivity).apply {
                            text = noteText
                            textSize = 12f
                            maxLines = 2
                            ellipsize = TextUtils.TruncateAt.END
                            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.ITALIC)
                            setTextColor(theme.accent)
                            setPadding(0, UiUtils.dp(this@ReaderActivity, 3f), 0, 0)
                        })
                    }
                    val rawChTitle = p.chapterTitle(hl.chapterIndex).trim()
                    val chLabel = if (rawChTitle.isNotEmpty()) rawChTitle else "Chapter ${hl.chapterIndex + 1}"
                    col.addView(TextView(this@ReaderActivity).apply {
                        text = chLabel
                        textSize = 11f
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        setTextColor(theme.muted)
                        setPadding(0, UiUtils.dp(this@ReaderActivity, 4f), 0, 0)
                    })
                    row.addView(col)

                    val delBtn = UiUtils.iconButton(this@ReaderActivity, R.drawable.ic_delete, theme.muted, 34f) {
                        val removeId = hl.id
                        items.removeAll { it.id == removeId }
                        bookHighlights = items.toList()
                        notifyDataSetChanged()
                        tabHighlights.text = if (bookHighlights.isNotEmpty()) "Highlights (${bookHighlights.size})" else "Highlights"
                        footerLeft.text = if (bookHighlights.size == 1) "1 highlight" else "${bookHighlights.size} highlights"
                        app.ioExecutor.execute {
                            runCatching { app.db.deleteHighlight(removeId) }
                        }
                        if (hl.chapterIndex == currentChapterIdx) {
                            currentChapterHighlights = currentChapterHighlights.filterNot { it.id == removeId }
                            if (activeEngineMode == EngineMode.WEBVIEW) {
                                webViewHost?.removeHighlight(removeId)
                            } else {
                                engineView?.removeHighlight(removeId)
                            }
                        }
                        if (items.isEmpty()) {
                            renderHighlightsTab()
                        }
                    }.apply {
                        isFocusable = false
                        isFocusableInTouchMode = false
                    }
                    row.addView(delBtn)
                    row.background = UiUtils.rippleBg(
                        Color.TRANSPARENT,
                        Color.argb(28, Color.red(theme.accent), Color.green(theme.accent), Color.blue(theme.accent)),
                        0f,
                        this@ReaderActivity
                    )
                    row.isClickable = true
                    row.isFocusable = false
                    row.setOnClickListener {
                        dialog.dismiss()
                        jumpToHighlight(hl)
                    }
                    return row
                }
            }
            listView.adapter = adapter
            listView.setOnItemClickListener { _, _, position, _ ->
                val hl = items[position]
                dialog.dismiss()
                jumpToHighlight(hl)
            }
            bodyHost.addView(listView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }

        fun renderBookmarksTab() {
            activeTab = TAB_BOOKMARKS
            styleTabs()
            headerTitle.text = "Bookmarks"
            headerActionBtn.visibility = View.VISIBLE
            headerActionBtn.text = "+ Add"
            headerActionBtn.setOnClickListener {
                toggleOrAddBookmark()
                bookBookmarks = app.db.getBookmarks(b.id)
                tabBookmarks.text = if (bookBookmarks.isNotEmpty()) "Bookmarks (${bookBookmarks.size})" else "Bookmarks"
                renderBookmarksTab()
            }

            bookBookmarks = app.db.getBookmarks(b.id)
            tabBookmarks.text = if (bookBookmarks.isNotEmpty()) "Bookmarks (${bookBookmarks.size})" else "Bookmarks"
            footerLeft.text = if (bookBookmarks.size == 1) "1 bookmark" else "${bookBookmarks.size} bookmarks"
            footerRight.text = if (bookBookmarks.isNotEmpty()) "Clear All" else ""
            footerRight.setOnClickListener(if (bookBookmarks.isNotEmpty()) {
                View.OnClickListener {
                    bookBookmarks.forEach { app.db.deleteBookmark(it.id) }
                    bookBookmarks = emptyList()
                    Toast.makeText(this, "Bookmarks cleared", Toast.LENGTH_SHORT).show()
                    renderBookmarksTab()
                }
            } else null)

            bodyHost.removeAllViews()
            if (bookBookmarks.isEmpty()) {
                bodyHost.addView(makeEmptyView("No bookmarks yet.\n\nTap \"+ Add\" or the bookmark icon in the top bar to save your spot."))
                return
            }

            val items = bookBookmarks.toMutableList()
            val listView = ListView(this).apply { dividerHeight = 0 }
            val adapter = object : ArrayAdapter<Bookmark>(this, 0, items) {
                override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                    val row = (convertView as? LinearLayout) ?: LinearLayout(this@ReaderActivity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(
                            UiUtils.dp(this@ReaderActivity, 18f),
                            UiUtils.dp(this@ReaderActivity, 10f),
                            UiUtils.dp(this@ReaderActivity, 8f),
                            UiUtils.dp(this@ReaderActivity, 10f)
                        )
                    }
                    row.removeAllViews()
                    val bm = items[position]
                    row.addView(TextView(this@ReaderActivity).apply {
                        text = bm.label
                        textSize = 14f
                        maxLines = 2
                        ellipsize = TextUtils.TruncateAt.END
                        setTextColor(theme.text)
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    })
                    val delBtn = UiUtils.iconButton(this@ReaderActivity, R.drawable.ic_delete, theme.muted, 34f) {
                        val removeId = bm.id
                        app.db.deleteBookmark(removeId)
                        items.removeAll { it.id == removeId }
                        bookBookmarks = items.toList()
                        tabBookmarks.text = if (bookBookmarks.isNotEmpty()) "Bookmarks (${bookBookmarks.size})" else "Bookmarks"
                        footerLeft.text = if (bookBookmarks.size == 1) "1 bookmark" else "${bookBookmarks.size} bookmarks"
                        notifyDataSetChanged()
                        if (items.isEmpty()) renderBookmarksTab()
                    }.apply {
                        isFocusable = false
                        isFocusableInTouchMode = false
                    }
                    row.addView(delBtn)
                    row.background = UiUtils.rippleBg(
                        Color.TRANSPARENT,
                        Color.argb(28, Color.red(theme.accent), Color.green(theme.accent), Color.blue(theme.accent)),
                        0f,
                        this@ReaderActivity
                    )
                    row.isClickable = true
                    row.isFocusable = false
                    row.setOnClickListener {
                        dialog.dismiss()
                        loadChapterAsync(bm.chapterIndex, bm.charOffset, false)
                    }
                    return row
                }
            }
            listView.adapter = adapter
            listView.setOnItemClickListener { _, _, position, _ ->
                val bm = items[position]
                dialog.dismiss()
                loadChapterAsync(bm.chapterIndex, bm.charOffset, false)
            }
            bodyHost.addView(listView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }

        tabChapters.setOnClickListener { renderChaptersTab() }
        tabHighlights.setOnClickListener { renderHighlightsTab() }
        tabBookmarks.setOnClickListener { renderBookmarksTab() }

        // Pre-fetch counts lazily so tab badges stay snappy without blocking dialog open
        app.ioExecutor.execute {
            val hls = runCatching { app.db.getHighlightsForBook(b.id) }.getOrDefault(emptyList())
            val bmCount = runCatching { app.db.getBookmarks(b.id).size }.getOrDefault(0)
            mainHandler.post {
                if (!dialog.isShowing || isFinishing || isDestroyed) return@post
                bookHighlights = hls
                highlightsLoaded = true
                tabHighlights.text = if (hls.isNotEmpty()) "Highlights (${hls.size})" else "Highlights"
                tabBookmarks.text = if (bmCount > 0) "Bookmarks ($bmCount)" else "Bookmarks"
                if (activeTab == TAB_HIGHLIGHTS) renderHighlightsTab()
            }
        }

        when (initialTab) {
            TAB_HIGHLIGHTS -> renderHighlightsTab()
            TAB_BOOKMARKS -> renderBookmarksTab()
            else -> renderChaptersTab()
        }
        trackDialog(dialog).show()
    }

    private fun makeDialogTab(label: String, theme: ReadingTheme): TextView = TextView(this).apply {
        text = label
        textSize = 11.5f
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        gravity = Gravity.CENTER
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        setTextColor(theme.text)
        setPadding(UiUtils.dp(this@ReaderActivity, 6f), UiUtils.dp(this@ReaderActivity, 7f), UiUtils.dp(this@ReaderActivity, 6f), UiUtils.dp(this@ReaderActivity, 7f))
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            leftMargin = UiUtils.dp(this@ReaderActivity, 3f)
            rightMargin = UiUtils.dp(this@ReaderActivity, 3f)
        }
    }

    private fun jumpToHighlight(hl: BookHighlight) {
        if (hl.chapterIndex == currentChapterIdx) {
            if (activeEngineMode == EngineMode.WEBVIEW) {
                webViewHost?.scrollToHighlight(hl.id)
            } else {
                engineView?.scrollToHighlight(hl.id)
            }
        } else {
            pendingHighlightScrollId = hl.id
            loadChapterAsync(hl.chapterIndex, hl.startOffset, false)
        }
    }

    private fun showJumpToChapterDialog(displayItems: List<org.paperlight.ereader.data.TocItem>, activeTocPos: Int) {
        val totalEntries = displayItems.size.coerceAtLeast(1)
        val theme = app.prefs.effectiveTheme(this)
        val et = EditText(this).apply {
            hint = "1 – $totalEntries"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setText("${(activeTocPos + 1).coerceIn(1, totalEntries)}")
            setTextColor(theme.text)
            setHintTextColor(theme.muted)
            backgroundTintList = ColorStateList.valueOf(theme.accent)
        }
        UiUtils.themedDialog(this, theme)
            .setTitle("Jump to Chapter (1–$totalEntries)")
            .setMessage("Enter the section number from the table of contents.")
            .setView(et)
            .setPositiveButton("Go") { _, _ ->
                val targetPos = (et.text.toString().toIntOrNull() ?: 1).coerceIn(1, totalEntries) - 1
                loadChapterAsync(displayItems[targetPos].chapterIndex, 0, false)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showBookmarksDialog() {
        val b = book ?: return
        val list = app.db.getBookmarks(b.id)
        if (list.isEmpty()) {
            UiUtils.themedDialog(this, app.prefs.effectiveTheme(this))
                .setTitle("Bookmarks")
                .setMessage("No bookmarks yet. Tap the bookmark icon in the top bar to save your spot.")
                .setPositiveButton("Add Here") { _, _ -> toggleOrAddBookmark() }
                .setNegativeButton("Close", null)
                .show()
            return
        }
        val items = list.map { it.label }.toTypedArray()
        UiUtils.themedDialog(this, app.prefs.effectiveTheme(this))
            .setTitle("Bookmarks (${list.size})")
            .setItems(items) { _, which ->
                val bm = list[which]
                when (b.format) {
                    BookFormat.PDF -> pdfView?.goToPage(bm.chapterIndex)
                    BookFormat.CBZ -> cbzView?.goToPage(bm.chapterIndex)
                    else -> loadChapterAsync(bm.chapterIndex, bm.charOffset, false)
                }
            }
            .setPositiveButton("Add Here") { _, _ -> toggleOrAddBookmark() }
            .setNeutralButton("Clear All") { _, _ ->
                list.forEach { app.db.deleteBookmark(it.id) }
                Toast.makeText(this, "Bookmarks cleared", Toast.LENGTH_SHORT).show()
            }
            .show()
    }

    private fun showSearchDialog() {
        val p = parser ?: return
        val theme = app.prefs.effectiveTheme(this)
        val input = EditText(this).apply {
            hint = "Search text in book…"
            setTextColor(theme.text)
            setHintTextColor(theme.muted)
            backgroundTintList = ColorStateList.valueOf(theme.accent)
        }
        val dlg = UiUtils.themedDialog(this, theme)
            .setTitle("Search in Book")
            .setView(input)
            .setPositiveButton("Search") { _, _ ->
                val q = input.text.toString().trim()
                if (q.isNotEmpty()) runBookSearch(q)
            }
            .setNegativeButton("Cancel", null)
            .create()
        trackDialog(dlg).show()
    }

    private fun runBookSearch(query: String) {
        val p = parser ?: return
        val q = query.trim()
        if (q.isEmpty()) return
        Toast.makeText(this, "Searching…", Toast.LENGTH_SHORT).show()
        app.ioExecutor.execute {
            val hits = p.search(q)
            mainHandler.post {
                if (isFinishing || isDestroyed) return@post
                if (hits.isEmpty()) {
                    Toast.makeText(this, "No matches found for \"$q\"", Toast.LENGTH_SHORT).show()
                } else {
                    val labels = hits.map { "${it.chapterTitle}\n\"…${it.snippet}…\"" }.toTypedArray()
                    val dlg = UiUtils.themedDialog(this, app.prefs.effectiveTheme(this))
                        .setTitle("${hits.size} Matches for \"$q\"")
                        .setItems(labels) { _, which ->
                            val h = hits[which]
                            if (h.chapterIndex == currentChapterIdx && activeEngineMode != EngineMode.WEBVIEW) {
                                engineView?.highlightSearchMatch(q, h.charOffset)
                            } else {
                                loadChapterAsync(h.chapterIndex, h.charOffset, false, highlightQuery = q)
                            }
                        }
                        .create()
                    trackDialog(dlg).show()
                }
            }
        }
    }

    // --- TEXT SELECTION, HIGHLIGHTS & DICTIONARY ---
    private fun loadHighlightsForChapterAsync(chapterIdx: Int) {
        val bId = book?.id ?: return
        val seq = highlightsLoadSeq.incrementAndGet()
        app.ioExecutor.execute {
            val loaded = runCatching { app.db.getHighlightsForChapter(bId, chapterIdx) }.getOrDefault(emptyList())
            mainHandler.post {
                if (isFinishing || isDestroyed || highlightsLoadSeq.get() != seq || currentChapterIdx != chapterIdx) return@post
                currentChapterHighlights = loaded
                currentChapterHighlightsForIdx = chapterIdx
                if (activeEngineMode == EngineMode.WEBVIEW) {
                    webViewHost?.setHighlights(loaded)
                } else {
                    engineView?.setHighlights(loaded)
                }
                val scrollTarget = pendingHighlightScrollId
                if (scrollTarget != null) {
                    pendingHighlightScrollId = null
                    if (activeEngineMode == EngineMode.WEBVIEW) {
                        webViewHost?.scrollToHighlight(scrollTarget)
                    } else {
                        engineView?.scrollToHighlight(scrollTarget)
                    }
                }
            }
        }
    }

    private fun handleTextSelected(selection: TextSelectionInfo) {
        if (!isTextFormat() || selection.quoteText.isBlank()) return
        if (hudVisible) {
            hudVisible = false
            topOverlay.animate().cancel()
            bottomOverlay.animate().cancel()
            topOverlay.visibility = View.GONE
            bottomOverlay.visibility = View.GONE
            dismissStyleSheet()
        }
        activeSelection = selection
        showSelectionBar(selection)
    }

    private fun showSelectionBar(selection: TextSelectionInfo) {
        dismissSelectionBar()
        val theme = app.prefs.effectiveTheme(this)
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = UiUtils.roundedBg(theme.surface, 14f, this@ReaderActivity, theme.divider, 1f)
            elevation = UiUtils.dpF(this@ReaderActivity, 10f)
            setPadding(
                UiUtils.dp(this@ReaderActivity, 10f),
                UiUtils.dp(this@ReaderActivity, 7f),
                UiUtils.dp(this@ReaderActivity, 10f),
                UiUtils.dp(this@ReaderActivity, 7f)
            )
        }

        // Row 1: Copy | Define | Find | Close
        val actionRowSel = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        actionRowSel.addView(selectionActionChip("Copy", R.drawable.ic_copy, theme) {
            copyToClipboard(selection.quoteText, "Copied selection")
            clearActiveSelection()
        })
        actionRowSel.addView(selectionActionChip("Define", R.drawable.ic_dictionary, theme) {
            val text = selection.quoteText
            clearActiveSelection()
            openDictionary(text)
        })
        actionRowSel.addView(selectionActionChip("Find", R.drawable.ic_search, theme) {
            val q = DictionaryDialog.normalizeQuery(selection.quoteText).ifEmpty { selection.quoteText.trim() }
            clearActiveSelection()
            runBookSearch(q)
        })
        actionRowSel.addView(UiUtils.iconButton(this, R.drawable.ic_close, theme.muted, 32f) {
            clearActiveSelection()
        })
        bar.addView(actionRowSel)

        // Hairline divider between actions and highlight swatches
        bar.addView(View(this).apply {
            setBackgroundColor(theme.divider)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UiUtils.dp(this@ReaderActivity, 1f)).apply {
                topMargin = UiUtils.dp(this@ReaderActivity, 5f)
                bottomMargin = UiUtils.dp(this@ReaderActivity, 6f)
            }
        })

        // Row 2: Highlight icon + 5 one-tap color swatches
        val swatchRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(UiUtils.dp(this@ReaderActivity, 4f), 0, UiUtils.dp(this@ReaderActivity, 4f), UiUtils.dp(this@ReaderActivity, 2f))
        }
        swatchRow.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_highlight)
            imageTintList = ColorStateList.valueOf(theme.muted)
            layoutParams = LinearLayout.LayoutParams(UiUtils.dp(this@ReaderActivity, 18f), UiUtils.dp(this@ReaderActivity, 18f)).apply {
                rightMargin = UiUtils.dp(this@ReaderActivity, 10f)
            }
        })
        for (hlColor in HighlightColor.entries) {
            val swatchWrap = FrameLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(0, UiUtils.dp(this@ReaderActivity, 32f), 1f)
                isClickable = true
                isFocusable = true
                background = UiUtils.rippleBg(
                    Color.TRANSPARENT,
                    Color.argb(35, Color.red(theme.accent), Color.green(theme.accent), Color.blue(theme.accent)),
                    16f,
                    this@ReaderActivity
                )
                setOnClickListener {
                    saveHighlightFromSelection(selection, hlColor)
                }
            }
            val dotColor = parseHexSafe(hlColor.colorHex, theme.accent)
            swatchWrap.addView(View(this).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(dotColor)
                    setStroke(UiUtils.dp(this@ReaderActivity, 1.2f), theme.divider)
                }
                layoutParams = FrameLayout.LayoutParams(UiUtils.dp(this@ReaderActivity, 24f), UiUtils.dp(this@ReaderActivity, 24f), Gravity.CENTER)
            })
            swatchRow.addView(swatchWrap)
        }
        bar.addView(swatchRow)

        val lp = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START)
        selectionBar = bar
        root.addView(bar, lp)

        // Position after layout so bar dimensions are exact and clamped inside safe bounds
        bar.visibility = View.INVISIBLE
        bar.post {
            if (selectionBar !== bar || isFinishing || isDestroyed) return@post
            val sideMargin = UiUtils.dp(this, 14f)
            val usableW = (root.width - root.paddingLeft - root.paddingRight).coerceAtLeast(1)
            val maxBarW = (usableW - sideMargin * 2).coerceAtLeast(UiUtils.dp(this, 200f))
            var barW = bar.width.takeIf { it > 0 } ?: UiUtils.dp(this, 260f)
            if (barW > maxBarW) {
                (bar.layoutParams as? FrameLayout.LayoutParams)?.let { blp ->
                    blp.width = maxBarW
                    bar.layoutParams = blp
                }
                barW = maxBarW
            }
            val barH = bar.height.takeIf { it > 0 } ?: UiUtils.dp(this, 88f)
            val activeView = contentHost.getChildAt(0)
            val offsetX = contentHost.left + (activeView?.left ?: 0)
            val offsetY = contentHost.top + (activeView?.top ?: 0)
            val selRect = RectF(
                selection.rect.left + offsetX,
                selection.rect.top + offsetY,
                selection.rect.right + offsetX,
                selection.rect.bottom + offsetY
            )
            val padL = root.paddingLeft + sideMargin
            val padR = root.width - root.paddingRight - sideMargin
            val padT = root.paddingTop + UiUtils.dp(this, 12f)
            val padB = root.height - root.paddingBottom - UiUtils.dp(this, 14f)
            val targetX = (selRect.centerX() - barW / 2f).coerceIn(padL.toFloat(), (padR - barW).coerceAtLeast(padL).toFloat())
            val aboveGap = UiUtils.dpF(this, 16f)
            val belowGap = UiUtils.dpF(this, 36f)
            val aboveY = selRect.top - barH - aboveGap
            val belowY = selRect.bottom + belowGap
            val targetY = when {
                aboveY >= padT -> aboveY
                belowY + barH <= padB -> belowY
                else -> (padB - barH).coerceAtLeast(padT).toFloat()
            }
            bar.x = targetX
            bar.y = targetY
            bar.visibility = View.VISIBLE
            if (!app.prefs.lowRamMode) {
                bar.alpha = 0f
                bar.animate().alpha(1f).setDuration(110L).start()
            }
        }
    }

    private fun selectionActionChip(label: String, iconRes: Int, theme: ReadingTheme, onClick: () -> Unit): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = UiUtils.rippleBg(
                Color.TRANSPARENT,
                Color.argb(30, Color.red(theme.accent), Color.green(theme.accent), Color.blue(theme.accent)),
                8f,
                this@ReaderActivity
            )
            setPadding(
                UiUtils.dp(this@ReaderActivity, 9f),
                UiUtils.dp(this@ReaderActivity, 6f),
                UiUtils.dp(this@ReaderActivity, 9f),
                UiUtils.dp(this@ReaderActivity, 6f)
            )
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
            addView(ImageView(this@ReaderActivity).apply {
                setImageResource(iconRes)
                imageTintList = ColorStateList.valueOf(theme.text)
                layoutParams = LinearLayout.LayoutParams(UiUtils.dp(this@ReaderActivity, 17f), UiUtils.dp(this@ReaderActivity, 17f)).apply {
                    rightMargin = UiUtils.dp(this@ReaderActivity, 5f)
                }
            })
            addView(TextView(this@ReaderActivity).apply {
                text = label
                textSize = 12.5f
                maxLines = 1
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                setTextColor(theme.text)
            })
        }
    }

    private fun saveHighlightFromSelection(selection: TextSelectionInfo, color: HighlightColor) {
        val b = book ?: return
        val chIdx = currentChapterIdx
        val now = System.currentTimeMillis()
        val draft = BookHighlight(
            bookId = b.id,
            chapterIndex = chIdx,
            quoteText = selection.quoteText,
            prefixContext = selection.prefixContext,
            suffixContext = selection.suffixContext,
            startOffset = selection.startOffset,
            endOffset = selection.endOffset,
            colorKey = color.key,
            createdAt = now,
            updatedAt = now
        )
        clearActiveSelection()
        app.ioExecutor.execute {
            val newId = runCatching { app.db.addHighlight(draft) }.getOrDefault(-1L)
            mainHandler.post {
                if (isFinishing || isDestroyed) return@post
                if (newId <= 0L) {
                    Toast.makeText(this, "Could not save highlight", Toast.LENGTH_SHORT).show()
                    return@post
                }
                val saved = draft.copy(id = newId)
                if (currentChapterIdx == chIdx) {
                    currentChapterHighlights = currentChapterHighlights + saved
                    currentChapterHighlightsForIdx = chIdx
                    if (activeEngineMode == EngineMode.WEBVIEW) {
                        webViewHost?.addOrUpdateHighlight(saved)
                    } else {
                        engineView?.addOrUpdateHighlight(saved)
                    }
                }
                Toast.makeText(this, "Highlighted (${color.label})", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun handleHighlightTapped(tap: HighlightTapInfo) {
        if (!isTextFormat()) return
        dismissSelectionBar()
        val local = currentChapterHighlights.firstOrNull { it.id == tap.highlightId }
        if (local != null) {
            showHighlightEditDialog(local)
            return
        }
        app.ioExecutor.execute {
            val found = runCatching { app.db.getHighlight(tap.highlightId) }.getOrNull()
            mainHandler.post {
                if (isFinishing || isDestroyed) return@post
                if (found != null) {
                    showHighlightEditDialog(found)
                }
            }
        }
    }

    private fun showHighlightEditDialog(initial: BookHighlight) {
        val theme = app.prefs.effectiveTheme(this)
        var current = initial
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(theme.surface)
            setPadding(
                UiUtils.dp(this@ReaderActivity, 18f),
                UiUtils.dp(this@ReaderActivity, 16f),
                UiUtils.dp(this@ReaderActivity, 18f),
                UiUtils.dp(this@ReaderActivity, 12f)
            )
        }

        // Quote snippet with colored left bar
        val quoteRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
            setPadding(0, 0, 0, UiUtils.dp(this@ReaderActivity, 12f))
        }
        val accentStripe = View(this).apply {
            setBackgroundColor(parseHexSafe(HighlightColor.fromKey(current.colorKey).colorHex, theme.accent))
            layoutParams = LinearLayout.LayoutParams(UiUtils.dp(this@ReaderActivity, 4f), ViewGroup.LayoutParams.MATCH_PARENT).apply {
                rightMargin = UiUtils.dp(this@ReaderActivity, 10f)
            }
        }
        quoteRow.addView(accentStripe)
        quoteRow.addView(TextView(this).apply {
            text = current.quoteText
            textSize = 13.5f
            maxLines = 4
            ellipsize = TextUtils.TruncateAt.END
            typeface = Typeface.create(Typeface.SERIF, Typeface.ITALIC)
            setTextColor(theme.text)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        container.addView(quoteRow)

        // Color swatches row
        val swatchViews = ArrayList<Pair<HighlightColor, View>>()
        val colorRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, UiUtils.dp(this@ReaderActivity, 12f))
        }
        fun refreshSwatches(selectedKey: String) {
            val selColor = HighlightColor.fromKey(selectedKey)
            accentStripe.setBackgroundColor(parseHexSafe(selColor.colorHex, theme.accent))
            for ((c, dot) in swatchViews) {
                val active = c.key == selColor.key
                dot.background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(parseHexSafe(c.colorHex, theme.accent))
                    setStroke(
                        UiUtils.dp(this@ReaderActivity, if (active) 2.5f else 1f),
                        if (active) theme.text else theme.divider
                    )
                }
            }
        }
        for (hlColor in HighlightColor.entries) {
            val wrap = FrameLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(0, UiUtils.dp(this@ReaderActivity, 36f), 1f)
                isClickable = true
                isFocusable = true
                background = UiUtils.rippleBg(
                    Color.TRANSPARENT,
                    Color.argb(30, Color.red(theme.accent), Color.green(theme.accent), Color.blue(theme.accent)),
                    18f,
                    this@ReaderActivity
                )
            }
            val dot = View(this).apply {
                layoutParams = FrameLayout.LayoutParams(UiUtils.dp(this@ReaderActivity, 26f), UiUtils.dp(this@ReaderActivity, 26f), Gravity.CENTER)
            }
            wrap.addView(dot)
            swatchViews.add(hlColor to dot)
            wrap.setOnClickListener {
                if (current.colorKey == hlColor.key) return@setOnClickListener
                val updated = current.copy(colorKey = hlColor.key, updatedAt = System.currentTimeMillis())
                current = updated
                refreshSwatches(updated.colorKey)
                applyHighlightUpdate(updated)
            }
            colorRow.addView(wrap)
        }
        refreshSwatches(current.colorKey)
        container.addView(colorRow)

        // Optional note input
        val noteInput = EditText(this).apply {
            hint = "Add a short note…"
            setText(current.note.orEmpty())
            maxLines = 3
            textSize = 13.5f
            setTextColor(theme.text)
            setHintTextColor(theme.muted)
            backgroundTintList = ColorStateList.valueOf(theme.accent)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = UiUtils.dp(this@ReaderActivity, 8f)
            }
        }
        container.addView(noteInput)

        // Action row: Copy | Define | Delete | Save
        val dlg = UiUtils.themedDialog(this, theme)
            .setView(container)
            .create()

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = UiUtils.dp(this@ReaderActivity, 4f)
            }
        }
        btnRow.addView(UiUtils.iconButton(this, R.drawable.ic_copy, theme.text, 38f) {
            copyToClipboard(current.quoteText, "Copied highlight")
            dlg.dismiss()
        })
        if (current.quoteText.length <= 120) {
            btnRow.addView(UiUtils.iconButton(this, R.drawable.ic_dictionary, theme.text, 38f) {
                val quote = current.quoteText
                dlg.dismiss()
                openDictionary(quote)
            })
        }
        btnRow.addView(UiUtils.iconButton(this, R.drawable.ic_delete, Color.parseColor("#C24A4A"), 38f) {
            val delId = current.id
            dlg.dismiss()
            deleteHighlightById(delId)
        })
        btnRow.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        })
        btnRow.addView(TextView(this).apply {
            text = "Save"
            textSize = 13f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setTextColor(Color.WHITE)
            background = UiUtils.roundedBg(theme.accent, 8f, this@ReaderActivity)
            setPadding(
                UiUtils.dp(this@ReaderActivity, 16f),
                UiUtils.dp(this@ReaderActivity, 8f),
                UiUtils.dp(this@ReaderActivity, 16f),
                UiUtils.dp(this@ReaderActivity, 8f)
            )
            setOnClickListener {
                val trimmedNote = noteInput.text.toString().trim().ifEmpty { null }
                if (trimmedNote != current.note?.trim()?.ifEmpty { null }) {
                    val updated = current.copy(note = trimmedNote, updatedAt = System.currentTimeMillis())
                    applyHighlightUpdate(updated)
                    Toast.makeText(this@ReaderActivity, "Note saved", Toast.LENGTH_SHORT).show()
                }
                dlg.dismiss()
            }
        })
        container.addView(btnRow)
        trackDialog(dlg).show()
    }

    private fun applyHighlightUpdate(updated: BookHighlight) {
        if (updated.chapterIndex == currentChapterIdx) {
            currentChapterHighlights = currentChapterHighlights.map { if (it.id == updated.id) updated else it }
            if (activeEngineMode == EngineMode.WEBVIEW) {
                webViewHost?.addOrUpdateHighlight(updated)
            } else {
                engineView?.addOrUpdateHighlight(updated)
            }
        }
        app.ioExecutor.execute {
            runCatching { app.db.updateHighlight(updated) }
        }
    }

    private fun deleteHighlightById(id: Long) {
        currentChapterHighlights = currentChapterHighlights.filterNot { it.id == id }
        if (activeEngineMode == EngineMode.WEBVIEW) {
            webViewHost?.removeHighlight(id)
        } else {
            engineView?.removeHighlight(id)
        }
        app.ioExecutor.execute {
            runCatching { app.db.deleteHighlight(id) }
        }
        Toast.makeText(this, "Highlight deleted", Toast.LENGTH_SHORT).show()
    }

    private fun openDictionary(rawText: String) {
        val theme = app.prefs.effectiveTheme(this)
        val dlg = DictionaryDialog.show(
            activity = this,
            rawText = rawText,
            theme = theme,
            onFindInBook = { query -> runBookSearch(query) }
        )
        if (dlg != null) {
            trackDialog(dlg)
        }
    }

    private fun copyToClipboard(text: String, toastMessage: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText("Paperlight", text))
        Toast.makeText(this, toastMessage, Toast.LENGTH_SHORT).show()
    }

    private fun dismissSelectionBar() {
        val bar = selectionBar ?: return
        bar.animate().cancel()
        root.removeView(bar)
        selectionBar = null
        activeSelection = null
    }

    private fun clearActiveSelection() {
        dismissSelectionBar()
        if (activeEngineMode == EngineMode.WEBVIEW) {
            webViewHost?.clearSelection()
        } else {
            engineView?.clearSelection()
        }
    }

    private fun trackDialog(dialog: Dialog): Dialog {
        activeDialog?.let { prev ->
            if (prev !== dialog && prev.isShowing) {
                runCatching { prev.dismiss() }
            }
        }
        activeDialog = dialog
        dialog.setOnDismissListener {
            if (activeDialog === dialog) activeDialog = null
        }
        return dialog
    }

    private fun parseHexSafe(hex: String, fallback: Int): Int {
        return try {
            Color.parseColor(hex)
        } catch (_: Throwable) {
            fallback
        }
    }

    private fun showStyleSheet() {
        dismissStyleSheet()
        clearActiveSelection()
        bottomOverlay.visibility = View.GONE
        val theme = app.prefs.effectiveTheme(this)
        val sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(theme.surface)
            setPadding(UiUtils.dp(this@ReaderActivity, 18f), UiUtils.dp(this@ReaderActivity, 14f), UiUtils.dp(this@ReaderActivity, 18f), UiUtils.dp(this@ReaderActivity, 20f))
        }

        // Header + close
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        head.addView(TextView(this).apply {
            text = "Display & Engine"
            textSize = 15.5f
            typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
            setTextColor(theme.text)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        head.addView(UiUtils.iconButton(this, R.drawable.ic_close, theme.muted, 34f) {
            dismissStyleSheet()
        })
        sheet.addView(head)

        // Engine quick switcher pills
        sheet.addView(sheetLabel("TEXT ENGINE", theme))
        val engineRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (mode in EngineMode.entries) {
            val selected = app.prefs.engineMode == mode
            val shortName = when (mode) {
                EngineMode.RICH -> "Modern Rich"
                EngineMode.WEBVIEW -> "WebView (Fallback)"
            }
            engineRow.addView(TextView(this).apply {
                text = shortName
                textSize = 11.5f
                gravity = Gravity.CENTER
                setTextColor(if (selected) Color.WHITE else theme.text)
                background = UiUtils.roundedBg(
                    if (selected) theme.accent else theme.bg, 8f, this@ReaderActivity,
                    if (selected) 0 else theme.divider, 1f
                )
                setPadding(UiUtils.dp(this@ReaderActivity, 8f), UiUtils.dp(this@ReaderActivity, 8f), UiUtils.dp(this@ReaderActivity, 8f), UiUtils.dp(this@ReaderActivity, 8f))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    rightMargin = UiUtils.dp(this@ReaderActivity, 6f)
                }
                setOnClickListener {
                    if (mode == EngineMode.WEBVIEW && app.prefs.lowRamMode) {
                        Toast.makeText(this@ReaderActivity, "Warning: WebView uses high RAM on 2 GB devices.", Toast.LENGTH_SHORT).show()
                    }
                    app.prefs.engineMode = mode
                    activeEngineMode = mode
                    attachTextEngineView(if (app.prefs.showStatusStrip) UiUtils.dp(this@ReaderActivity, 22f) else UiUtils.dp(this@ReaderActivity, 4f))
                    loadChapterAsync(currentChapterIdx, currentCharOffset, false)
                    showStyleSheet()
                }
            })
        }
        sheet.addView(engineRow)

        // Theme Swatches (instant live in-place switching — zero recreate!)
        sheet.addView(sheetLabel("THEME", theme))
        val themeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (t in ReadingTheme.entries) {
            val active = theme == t
            themeRow.addView(TextView(this).apply {
                text = "Aa"
                textSize = 12f
                gravity = Gravity.CENTER
                setTextColor(t.text)
                background = UiUtils.roundedBg(t.bg, 8f, this@ReaderActivity, if (active) theme.accent else theme.divider, if (active) 2f else 1f)
                layoutParams = LinearLayout.LayoutParams(0, UiUtils.dp(this@ReaderActivity, 36f), 1f).apply {
                    rightMargin = UiUtils.dp(this@ReaderActivity, 5f)
                }
                setOnClickListener {
                    app.prefs.followSystemDark = false
                    app.prefs.theme = t
                    if (t.isDark) app.prefs.preferredDarkTheme = t else app.prefs.preferredLightTheme = t
                    applyThemeLive()
                    showStyleSheet()
                }
            })
        }
        sheet.addView(themeRow)

        // Font Family (3 clean rows: Book/Serif/Sans, Garamond/Baskerville/Lora, Crimson/Cond/Mono + TTF button)
        val fontHeaderSuffix = if (bookFontName != null && (app.prefs.useBookEmbeddedFonts || app.prefs.fontFamily == FontFamilyOption.BOOK)) {
            " · $bookFontName"
        } else ""
        val fontHeaderRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        fontHeaderRow.addView(sheetLabel("FONT$fontHeaderSuffix", theme).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        fontHeaderRow.addView(TextView(this).apply {
            text = if (app.prefs.fontFamily == FontFamilyOption.CUSTOM && app.prefs.customFontPath != null) "Custom TTF ✓" else "TTF…"
            textSize = 10.5f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setTextColor(if (app.prefs.fontFamily == FontFamilyOption.CUSTOM && app.prefs.customFontPath != null) Color.WHITE else theme.accent)
            background = UiUtils.roundedBg(
                if (app.prefs.fontFamily == FontFamilyOption.CUSTOM && app.prefs.customFontPath != null) theme.accent else Color.TRANSPARENT,
                7f,
                this@ReaderActivity,
                theme.accent,
                1f
            )
            setPadding(UiUtils.dp(this@ReaderActivity, 8f), UiUtils.dp(this@ReaderActivity, 3f), UiUtils.dp(this@ReaderActivity, 8f), UiUtils.dp(this@ReaderActivity, 3f))
            setOnClickListener {
                if (app.prefs.customFontPath == null) {
                    pickCustomFont()
                } else {
                    app.prefs.useBookEmbeddedFonts = false
                    app.prefs.fontFamily = FontFamilyOption.CUSTOM
                    applyLiveStyle()
                    showStyleSheet()
                }
            }
            setOnLongClickListener {
                pickCustomFont()
                true
            }
        })
        sheet.addView(fontHeaderRow)
        val orderedFonts = listOf(
            FontFamilyOption.BOOK, FontFamilyOption.SERIF, FontFamilyOption.SANS,
            FontFamilyOption.GARAMOND, FontFamilyOption.BASKERVILLE, FontFamilyOption.LORA,
            FontFamilyOption.CRIMSON, FontFamilyOption.CONDENSED, FontFamilyOption.MONO
        )
        val usingEmbeddedNow = app.prefs.useBookEmbeddedFonts && bookTypeface != null
        for (rowStart in orderedFonts.indices step 3) {
            val fontRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    if (rowStart > 0) topMargin = UiUtils.dp(this@ReaderActivity, 5f)
                }
            }
            for (c in 0 until 3) {
                val f = orderedFonts.getOrNull(rowStart + c) ?: continue
                val sel = if (f == FontFamilyOption.BOOK) {
                    usingEmbeddedNow || app.prefs.fontFamily == FontFamilyOption.BOOK
                } else {
                    !usingEmbeddedNow && app.prefs.fontFamily == f
                }
                val labelText = when (f) {
                    FontFamilyOption.CUSTOM -> "TTF…"
                    FontFamilyOption.BOOK -> if (bookTypeface != null) "Book ✓" else "Book"
                    else -> f.label
                }
                fontRow.addView(TextView(this).apply {
                    text = labelText
                    textSize = 11.5f
                    gravity = Gravity.CENTER
                    setTextColor(if (sel) Color.WHITE else theme.text)
                    background = UiUtils.roundedBg(if (sel) theme.accent else theme.bg, 8f, this@ReaderActivity, if (sel) 0 else theme.divider, 1f)
                    setPadding(0, UiUtils.dp(this@ReaderActivity, 7f), 0, UiUtils.dp(this@ReaderActivity, 7f))
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (c < 2) rightMargin = UiUtils.dp(this@ReaderActivity, 5f)
                    }
                    setOnClickListener {
                        if (f == FontFamilyOption.CUSTOM && app.prefs.customFontPath == null) {
                            pickCustomFont()
                        } else if (f == FontFamilyOption.BOOK) {
                            app.prefs.useBookEmbeddedFonts = true
                            app.prefs.fontFamily = FontFamilyOption.BOOK
                            if (bookTypeface == null) {
                                Toast.makeText(this@ReaderActivity, "No embedded TTF/OTF in this book — using Serif fallback.", Toast.LENGTH_SHORT).show()
                            }
                            applyLiveStyle()
                            showStyleSheet()
                        } else {
                            app.prefs.useBookEmbeddedFonts = false
                            app.prefs.fontFamily = f
                            applyLiveStyle()
                            showStyleSheet()
                        }
                    }
                })
            }
            sheet.addView(fontRow)
        }

        // Font Size slider (updates label in-place without tearing down the sheet!)
        val sizeLabel = sheetLabel("SIZE (${String.format("%.1f", app.prefs.fontSizeSp)} sp)", theme)
        sheet.addView(sizeLabel)
        val sizeBar = SeekBar(this).apply {
            max = 24
            progress = (app.prefs.fontSizeSp - 12f).toInt().coerceIn(0, 24)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser) {
                        val spVal = 12f + p
                        app.prefs.fontSizeSp = spVal
                        sizeLabel.text = "SIZE (${String.format("%.1f", spVal)} sp)"
                        applyLiveStyle()
                    }
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        sheet.addView(sizeBar)

        // Line Spacing slider (live in-place)
        val lineLabel = sheetLabel("LINE SPACING (${String.format("%.2f", app.prefs.lineSpacingMult)}×)", theme)
        sheet.addView(lineLabel)
        val lineBar = SeekBar(this).apply {
            max = 11
            progress = ((app.prefs.lineSpacingMult - 1.1f) * 10f).toInt().coerceIn(0, 11)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser) {
                        val mult = 1.1f + p * 0.1f
                        app.prefs.lineSpacingMult = mult
                        lineLabel.text = "LINE SPACING (${String.format("%.2f", mult)}×)"
                        applyLiveStyle()
                    }
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        sheet.addView(lineBar)

        // Horizontal Margins slider (live in-place)
        val marginLabel = sheetLabel("MARGINS (${app.prefs.marginHorizontalDp} dp)", theme)
        sheet.addView(marginLabel)
        val marginBar = SeekBar(this).apply {
            max = 40
            progress = (app.prefs.marginHorizontalDp - 8).coerceIn(0, 40)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser) {
                        val m = 8 + p
                        app.prefs.marginHorizontalDp = m
                        marginLabel.text = "MARGINS ($m dp)"
                        applyLiveStyle()
                    }
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        sheet.addView(marginBar)

        // Brightness slider (live in-place)
        val curBright = if (app.prefs.screenBrightness in 0.02f..1f) (app.prefs.screenBrightness * 100f).toInt() else 50
        val brightLabel = sheetLabel("BRIGHTNESS ($curBright%)", theme)
        sheet.addView(brightLabel)
        val brightBar = SeekBar(this).apply {
            max = 97
            progress = (curBright - 3).coerceIn(0, 97)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser) {
                        val pct = 3 + p
                        val bVal = pct / 100f
                        app.prefs.screenBrightness = bVal
                        window.attributes = window.attributes.apply { screenBrightness = bVal }
                        brightLabel.text = "BRIGHTNESS ($pct%)"
                    }
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        sheet.addView(brightBar)

        // Auto-Scroll Speed slider (live in-place)
        val speedLabel = sheetLabel("AUTO-SCROLL SPEED (${app.prefs.autoScrollSpeedPxPerSec} px/s)", theme)
        sheet.addView(speedLabel)
        val speedBar = SeekBar(this).apply {
            max = 205
            progress = (app.prefs.autoScrollSpeedPxPerSec - 15).coerceIn(0, 205)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser) {
                        val spd = 15 + p
                        app.prefs.autoScrollSpeedPxPerSec = spd
                        speedLabel.text = "AUTO-SCROLL SPEED ($spd px/s)"
                    }
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        sheet.addView(speedBar)

        // Read Aloud (TTS) Speed presets
        sheet.addView(sheetLabel("READ ALOUD SPEED", theme))
        val ttsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val speeds = floatArrayOf(0.75f, 1.0f, 1.25f, 1.5f, 1.75f)
        for (sp in speeds) {
            val sel = kotlin.math.abs(app.prefs.ttsSpeed - sp) < 0.06f
            ttsRow.addView(TextView(this).apply {
                text = "${sp}×"
                textSize = 11f
                gravity = Gravity.CENTER
                setTextColor(if (sel) Color.WHITE else theme.text)
                background = UiUtils.roundedBg(if (sel) theme.accent else theme.bg, 8f, this@ReaderActivity, if (sel) 0 else theme.divider, 1f)
                setPadding(0, UiUtils.dp(this@ReaderActivity, 6f), 0, UiUtils.dp(this@ReaderActivity, 6f))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    rightMargin = UiUtils.dp(this@ReaderActivity, 4f)
                }
                setOnClickListener {
                    app.prefs.ttsSpeed = sp
                    tts?.setSpeechRate(sp)
                    showStyleSheet()
                }
            })
        }
        sheet.addView(ttsRow)

        // Toggle Chips Row
        val toggleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = UiUtils.dp(this@ReaderActivity, 10f)
            }
        }
        toggleRow.addView(toggleChip("Scroll", app.prefs.continuousScroll, theme) {
            app.prefs.continuousScroll = !app.prefs.continuousScroll
            applyLiveStyle()
            showStyleSheet()
        })
        toggleRow.addView(toggleChip("Justify", app.prefs.justifyText, theme) {
            app.prefs.justifyText = !app.prefs.justifyText
            applyLiveStyle()
            showStyleSheet()
        })
        toggleRow.addView(toggleChip("Indent", app.prefs.firstLineIndent, theme) {
            app.prefs.firstLineIndent = !app.prefs.firstLineIndent
            prefetchedChapters.clear()
            loadChapterAsync(currentChapterIdx, currentCharOffset, false)
            showStyleSheet()
        })
        toggleRow.addView(toggleChip("Bold", app.prefs.boldText, theme) {
            app.prefs.boldText = !app.prefs.boldText
            applyLiveStyle()
            showStyleSheet()
        })
        toggleRow.addView(toggleChip("Full", app.prefs.immersiveFullscreen, theme) {
            app.prefs.immersiveFullscreen = !app.prefs.immersiveFullscreen
            applyWindowFlags()
            showStyleSheet()
        })
        sheet.addView(toggleRow)

        val maxSheetH = (resources.displayMetrics.heightPixels * 0.72f).toInt()
        val scrollWrap = ScrollView(this).apply {
            setBackgroundColor(theme.surface)
            elevation = UiUtils.dpF(this@ReaderActivity, 12f)
            isVerticalScrollBarEnabled = true
            addView(sheet)
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM)
        }
        scrollWrap.addOnLayoutChangeListener { v, _, top, _, bottom, _, _, _, _ ->
            if (bottom - top > maxSheetH) {
                v.post {
                    val lp = v.layoutParams as? FrameLayout.LayoutParams ?: return@post
                    if (lp.height != maxSheetH) {
                        lp.height = maxSheetH
                        v.layoutParams = lp
                    }
                }
            }
        }
        styleSheet = sheet
        sheet.tag = scrollWrap
        root.addView(scrollWrap)
    }

    private fun sheetLabel(text: String, theme: ReadingTheme): TextView = TextView(this).apply {
        this.text = text
        textSize = 10f
        letterSpacing = 0.08f
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        setTextColor(theme.muted)
        setPadding(0, UiUtils.dp(this@ReaderActivity, 10f), 0, UiUtils.dp(this@ReaderActivity, 4f))
    }

    private fun toggleChip(label: String, active: Boolean, theme: ReadingTheme, onClick: () -> Unit): TextView =
        TextView(this).apply {
            text = label
            textSize = 11f
            gravity = Gravity.CENTER
            setTextColor(if (active) Color.WHITE else theme.text)
            background = UiUtils.roundedBg(if (active) theme.accent else theme.bg, 8f, this@ReaderActivity, if (active) 0 else theme.divider, 1f)
            setPadding(0, UiUtils.dp(this@ReaderActivity, 7f), 0, UiUtils.dp(this@ReaderActivity, 7f))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = UiUtils.dp(this@ReaderActivity, 4f)
            }
            setOnClickListener { onClick() }
        }

    private fun dismissStyleSheet() {
        val ss = styleSheet ?: return
        val wrap = ss.tag as? View ?: ss
        root.removeView(wrap)
        styleSheet = null
        if (hudVisible) {
            bottomOverlay.visibility = View.VISIBLE
            bottomOverlay.alpha = 1f
            bottomOverlay.translationY = 0f
        }
    }

    private fun applyLiveStyle() {
        if (activeEngineMode == EngineMode.WEBVIEW) {
            currentChapterData?.let {
                val hls = if (currentChapterHighlightsForIdx == currentChapterIdx) currentChapterHighlights else null
                webViewHost?.renderChapterHtml(it.html, hls)
            }
        } else {
            engineView?.applyStyleChanges(preserveReadingPosition = true)
        }
    }

    private fun pickCustomFont() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(intent, REQ_PICK_FONT)
        } catch (_: Throwable) {
            Toast.makeText(this, "No file picker found.", Toast.LENGTH_SHORT).show()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_PICK_FONT && resultCode == RESULT_OK) {
            val uri: Uri = data?.data ?: return
            try {
                val fontsDir = File(filesDir, "fonts").apply { mkdirs() }
                val dest = File(fontsDir, "custom_font.ttf")
                contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(dest).use { output -> input.copyTo(output) }
                }
                app.prefs.customFontPath = dest.absolutePath
                app.prefs.useBookEmbeddedFonts = false
                app.prefs.fontFamily = FontFamilyOption.CUSTOM
                applyLiveStyle()
                showStyleSheet()
            } catch (_: Throwable) {
                Toast.makeText(this, "Could not load font file.", Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (app.prefs.volumeKeysTurnPages) {
            when (keyCode) {
                KeyEvent.KEYCODE_VOLUME_DOWN -> {
                    when (book?.format) {
                        BookFormat.PDF -> pdfView?.nextPage()
                        BookFormat.CBZ -> cbzView?.nextPage()
                        else -> if (activeEngineMode == EngineMode.WEBVIEW) goNextChapter() else engineView?.nextPage()
                    }
                    return true
                }
                KeyEvent.KEYCODE_VOLUME_UP -> {
                    when (book?.format) {
                        BookFormat.PDF -> pdfView?.prevPage()
                        BookFormat.CBZ -> cbzView?.prevPage()
                        else -> if (activeEngineMode == EngineMode.WEBVIEW) goPrevChapter(true) else engineView?.prevPage()
                    }
                    return true
                }
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onResume() {
        super.onResume()
        val curTheme = app.prefs.effectiveTheme(this)
        if (appliedTheme != null && appliedTheme != curTheme) {
            applyThemeLive()
        } else {
            applyWindowFlags()
            if (appliedCbzRtl != app.prefs.cbzRtlMode && book?.format == BookFormat.CBZ) {
                appliedCbzRtl = app.prefs.cbzRtlMode
                topEnginePill.text = engineBadgeText()
                rebuildActionRow(curTheme)
            }
        }
        // If user switched engine inside SettingsActivity, apply immediately
        if (isTextFormat() && parser != null && app.prefs.engineMode != activeEngineMode) {
            activeEngineMode = app.prefs.engineMode
            attachTextEngineView(if (app.prefs.showStatusStrip) UiUtils.dp(this, 22f) else UiUtils.dp(this, 4f))
            loadChapterAsync(currentChapterIdx, currentCharOffset, false)
        }
        statusStrip.visibility = if (app.prefs.showStatusStrip) View.VISIBLE else View.GONE
        progressTrack.visibility = if (app.prefs.showProgressBar) View.VISIBLE else View.GONE
        if (appliedStatusStripPos != app.prefs.statusStripPosition) {
            appliedStatusStripPos = app.prefs.statusStripPosition
            val stripAtTop = appliedStatusStripPos == 1
            (statusStrip.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
                lp.gravity = if (stripAtTop) Gravity.TOP else Gravity.BOTTOM
                statusStrip.layoutParams = lp
            }
            statusStrip.setPadding(
                UiUtils.dp(this, 20f),
                if (stripAtTop) UiUtils.dp(this, 4f) else 0,
                UiUtils.dp(this, 20f),
                if (stripAtTop) 0 else UiUtils.dp(this, 6f)
            )
            val padPx = if (app.prefs.showStatusStrip) UiUtils.dp(this, 22f) else UiUtils.dp(this, 4f)
            if (isTextFormat() && contentHost.childCount > 0) {
                (contentHost.getChildAt(0).layoutParams as? FrameLayout.LayoutParams)?.let { clp ->
                    clp.topMargin = if (stripAtTop) padPx else 0
                    clp.bottomMargin = if (stripAtTop) 0 else padPx
                    contentHost.getChildAt(0).layoutParams = clp
                }
            }
        }
        lastStatusRight = ""
        val remChars = if (isTextFormat()) (currentChapterLen - currentCharOffset).coerceAtLeast(0) else -1
        updateStatus(currentChapterIdx, parser?.chapterCount ?: 1, lastGlobalProgress, lastStatusLeft, remChars)
    }

    override fun onPause() {
        super.onPause()
        mainHandler.removeCallbacks(saveRunnable)
        persistProgressAsync()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (selectionBar != null) {
            clearActiveSelection()
            return
        }
        if (styleSheet != null) {
            dismissStyleSheet()
            return
        }
        @Suppress("DEPRECATION")
        super.onBackPressed()
    }

    override fun onDestroy() {
        super.onDestroy()
        dismissSelectionBar()
        activeDialog?.let { runCatching { if (it.isShowing) it.dismiss() } }
        activeDialog = null
        stopReadAloud()
        tts?.shutdown()
        tts = null
        mainHandler.removeCallbacksAndMessages(null)
        prefetchedChapters.clear()
        webViewHost?.release()
        pdfView?.release()
        try { resolvedPdfPfd?.close() } catch (_: Throwable) {}
        resolvedPdfPfd = null
        cbzView?.release()
        parser?.close()
        // If this book used the temporary single-slot opaque-URI cache, free it on close
        resolvedBookFile?.let { f ->
            if (f.absolutePath.startsWith(File(cacheDir, "active_book").absolutePath)) {
                runCatching { f.delete() }
            }
        }
        runCatching { File(cacheDir, "active_fonts").deleteRecursively() }
    }

    companion object {
        const val EXTRA_BOOK_ID = "extra_book_id"
        private const val REQ_PICK_FONT = 2001
        private const val TAB_CHAPTERS = 0
        private const val TAB_HIGHLIGHTS = 1
        private const val TAB_BOOKMARKS = 2
    }
}
