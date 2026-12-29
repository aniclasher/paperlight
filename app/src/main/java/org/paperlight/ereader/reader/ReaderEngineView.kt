package org.paperlight.ereader.reader

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Build
import android.os.SystemClock
import android.text.Layout
import android.text.Spannable
import android.text.SpannableString
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.BackgroundColorSpan
import android.text.style.LineHeightSpan
import android.text.style.RelativeSizeSpan
import android.text.style.ReplacementSpan
import org.paperlight.ereader.parsers.HtmlLiteParser
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.widget.OverScroller
import org.paperlight.ereader.PaperlightApp
import org.paperlight.ereader.data.BookHighlight
import org.paperlight.ereader.data.BundledFonts
import org.paperlight.ereader.data.FontFamilyOption
import org.paperlight.ereader.data.HighlightColor
import org.paperlight.ereader.data.PageTurnMode
import org.paperlight.ereader.data.PrefsManager
import java.text.BreakIterator
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Shared selection / highlight payload returned by both [ReaderEngineView] and [WebViewReaderHost].
 * Coordinates in [rect] are view-local pixels relative to the reader view.
 */
data class TextSelectionInfo(
    val quoteText: String,
    val prefixContext: String,
    val suffixContext: String,
    val startOffset: Int,
    val endOffset: Int,
    val rect: RectF
)

data class HighlightTapInfo(
    val highlightId: Long,
    val rect: RectF
)

/**
 * Core high-speed native Canvas + StaticLayout rendering engine.
 *
 * Optimizations:
 * 1. Zero Chromium process (saves 100–250 MB RAM immediately).
 * 2. Off-UI-thread StaticLayout construction + fast vertical pagination with generation cancellation.
 * 3. Instant 0ms tap response (onSingleTapUp without 300ms double-tap delay).
 * 4. 1:1 interactive finger-tracking horizontal page drag with reusable bitmap buffers & subtle page shadow.
 * 5. Cached custom Typeface and O(log N) binary search for char-offset <-> page mapping.
 * 6. Full support for Follow System Dark Mode, search-match highlighting, and TTS position sync.
 */
class ReaderEngineView(
    context: Context,
    private val prefs: PrefsManager
) : View(context) {

    interface Listener {
        fun onCenterTap()
        fun onPositionChanged(charOffset: Int, chapterCharLength: Int, pageIndex: Int, pageCount: Int)
        fun onRequestNextChapter()
        fun onRequestPrevChapter()
        fun onBrightnessDrag(deltaFraction: Float)
        fun onImageLongPress(imageKey: String)
        fun onTextSelected(selection: TextSelectionInfo) {}
        fun onSelectionCleared() {}
        fun onHighlightTapped(tap: HighlightTapInfo) {}
    }

    var listener: Listener? = null

    private data class PageSlice(val startLine: Int, val endLine: Int, val topY: Int, val bottomY: Int)

    private data class ResolvedHighlight(
        val id: Long,
        val start: Int,
        val end: Int,
        val colorKey: String
    )

    private data class LayoutResult(
        val layout: StaticLayout,
        val pages: ArrayList<PageSlice>,
        val contentWidth: Int,
        val contentHeight: Int,
        val themeBg: Int
    )

    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private var content: CharSequence = ""
    private var layout: StaticLayout? = null
    private val pages = ArrayList<PageSlice>()
    private val layoutGeneration = AtomicInteger(0)

    private var currentPage = 0
    private var prevPageForAnim = -1
    private var animProgress = 1f
    private var animDirection = 1 // +1 next, -1 prev
    private var pageAnimator: ValueAnimator? = null

    // Reusable transition page bitmaps & canvases: turns StaticLayout redraws into <0.5ms GPU blits!
    private var animFromBmp: Bitmap? = null
    private var animToBmp: Bitmap? = null
    private var animFromCanvas: Canvas? = null
    private var animToCanvas: Canvas? = null
    private val animPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val shadowPaint = Paint()
    private var shadowShaderWidth = 0
    private var lastScrollNotifyMs = 0L

    // Cached custom typeface to avoid repeated disk I/O (invalidated if file changes in-place)
    private var cachedCustomFontPath: String? = null
    private var cachedCustomFontModMs: Long = -1L
    private var cachedCustomFontSize: Long = -1L
    private var cachedCustomTypeface: Typeface? = null
    private var bookEmbeddedTypeface: Typeface? = null

    fun setBookTypeface(tf: Typeface?) {
        if (bookEmbeddedTypeface === tf) return
        bookEmbeddedTypeface = tf
        if (layout != null && (prefs.useBookEmbeddedFonts || prefs.fontFamily == FontFamilyOption.BOOK)) {
            applyStyleChanges(preserveReadingPosition = true)
        }
    }

    // Search highlight span tracking & async layout status
    private var activeHighlightSpan: BackgroundColorSpan? = null
    private var layoutPending = false

    // Persistent user highlights & active text selection (drawn on Canvas: zero layout rebuilds,
    // zero StaticLayout race, zero interference with search highlights or TextLineSpacingSpan!)
    private val chapterHighlights = LinkedHashMap<Long, BookHighlight>()
    private val resolvedHighlights = ArrayList<ResolvedHighlight>()
    private var pendingScrollToHighlightId: Long? = null
    private val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val handleStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.5f)
        color = Color.WHITE
    }
    private val drawRect = RectF()
    private val startHandlePos = floatArrayOf(-1f, -1f) // bottom-center anchor in view coords
    private val endHandlePos = floatArrayOf(-1f, -1f)
    private var selStart = -1
    private var selEnd = -1
    private var cachedSelectedText = ""
    private var draggingHandle = HANDLE_NONE
    private var selectionActiveAtDown = false
    private var ignoreNextTapUp = false
    private val handleRadius = dp(9f)
    private val handleHitRadius = dp(26f)
    private val highlightCornerRadius = dp(2f)

    // Continuous scroll state
    private var scrollOffsetY = 0f
    private val scroller = OverScroller(context)

    // Gesture & interactive page drag state
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private var velocityTracker: VelocityTracker? = null
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var isDraggingBrightness = false
    private var isScrollingVertically = false
    private var isDraggingPage = false
    private var dragOffsetX = 0f
    private var dragTargetDirection = 0 // +1 = dragging left (next page), -1 = dragging right (prev page)
    private var dragHasAdjacentPage = false

    private var pendingCharOffset = 0
    private var lastContentWidth = 0
    private var lastContentHeight = 0

    // Auto-scroll (monotonic clock for jitter-free frame pacing)
    private var autoScrollActive = false
    private var lastAutoFrameMs = 0L
    private val autoScrollRunnable = object : Runnable {
        override fun run() {
            if (!autoScrollActive) return
            val now = SystemClock.uptimeMillis()
            val dt = ((now - lastAutoFrameMs).coerceIn(1L, 80L)) / 1000f
            lastAutoFrameMs = now
            if (prefs.continuousScroll) {
                val maxScroll = getMaxScrollY()
                val next = (scrollOffsetY + prefs.autoScrollSpeedPxPerSec * dt).coerceIn(0f, maxScroll)
                if (next != scrollOffsetY) {
                    scrollOffsetY = next
                    invalidate()
                    notifyPositionThrottled()
                }
                if (scrollOffsetY >= maxScroll && maxScroll > 0f) {
                    autoScrollActive = false
                    notifyPosition()
                    listener?.onRequestNextChapter()
                    return
                }
            }
            postOnAnimation(this)
        }
    }

    private val gestureDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onSingleTapUp(e: MotionEvent): Boolean {
            if (isDraggingBrightness || isDraggingPage || isScrollingVertically || ignoreNextTapUp) {
                ignoreNextTapUp = false
                return true
            }
            if (selectionActiveAtDown || hasActiveSelection()) {
                clearSelection()
                return true
            }
            val hit = findHighlightAt(e.x, e.y)
            if (hit != null) {
                listener?.onHighlightTapped(hit)
                return true
            }
            val w = width.coerceAtLeast(1)
            val xFrac = e.x / w
            when (prefs.tapZoneMode) {
                1 -> when {
                    xFrac < 0.30f -> nextPage()
                    xFrac > 0.70f -> prevPage()
                    else -> listener?.onCenterTap()
                }
                2 -> when {
                    xFrac < 0.30f || xFrac > 0.70f -> nextPage()
                    else -> listener?.onCenterTap()
                }
                else -> when {
                    xFrac < 0.30f -> prevPage()
                    xFrac > 0.70f -> nextPage()
                    else -> listener?.onCenterTap()
                }
            }
            return true
        }

        override fun onLongPress(e: MotionEvent) {
            if (isDraggingBrightness || isDraggingPage || isScrollingVertically || draggingHandle != HANDLE_NONE) return
            val key = findImageKeyAt(e.y)
            if (key != null) {
                performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                listener?.onImageLongPress(key)
                return
            }
            val offset = offsetForTouch(e.x, e.y, requireOnText = true)
            if (offset >= 0 && content.isNotEmpty()) {
                val (ws, we) = findWordBounds(content, offset)
                if (we > ws) {
                    selStart = ws
                    selEnd = we
                    cachedSelectedText = extractCleanText(content, ws, we)
                    ignoreNextTapUp = true
                    performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                    invalidate()
                    listener?.onTextSelected(buildSelectionInfo(ws, we))
                }
            }
        }

        override fun onFling(e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float): Boolean {
            if (isDraggingBrightness) return false
            if (prefs.continuousScroll) {
                val maxY = getMaxScrollY().toInt()
                scroller.fling(0, scrollOffsetY.toInt(), 0, (-velocityY).toInt(), 0, 0, 0, maxY)
                postInvalidateOnAnimation()
                return true
            }
            if (!isDraggingPage && abs(velocityX) > abs(velocityY) && abs(velocityX) > 350f) {
                if (velocityX < 0) nextPage() else prevPage()
                return true
            }
            return false
        }
    }).apply {
        // Disable double-tap wait so single taps turn pages with 0ms latency!
        setOnDoubleTapListener(null)
    }

    /** Exact hit-test for long-pressing any inline image inside the active chapter. */
    private fun findImageKeyAt(viewY: Float): String? {
        val lay = layout ?: return null
        val spanned = content as? Spanned ?: return null
        val marginV = dp(prefs.marginVerticalDp.toFloat())
        val layoutY = if (prefs.continuousScroll) {
            (viewY - marginV + scrollOffsetY).toInt()
        } else {
            val slice = pages.getOrNull(currentPage) ?: return null
            (viewY - marginV + slice.topY).toInt()
        }
        val line = lay.getLineForVertical(layoutY.coerceIn(0, lay.height.coerceAtLeast(1)))
        val lineStart = lay.getLineStart(line)
        val lineEnd = lay.getLineEnd(line)
        val spans = spanned.getSpans(
            lineStart, lineEnd,
            org.paperlight.ereader.parsers.HtmlLiteParser.ScaledBitmapSpan::class.java
        )
        return spans.firstOrNull()?.imageKey
    }

    private fun dp(v: Float): Float = v * resources.displayMetrics.density
    private fun sp(v: Float): Float = v * resources.displayMetrics.scaledDensity

    fun setChapterContent(
        spanned: CharSequence,
        initialCharOffset: Int = 0,
        goToLastPage: Boolean = false,
        highlightQuery: String? = null
    ) {
        pageAnimator?.cancel()
        activeHighlightSpan = null
        clearSelectionInternal(notify = true)
        chapterHighlights.clear()
        resolvedHighlights.clear()
        pendingScrollToHighlightId = null
        var targetOffset = if (goToLastPage) Int.MAX_VALUE else initialCharOffset.coerceAtLeast(0)
        // Apply search highlight BEFORE dispatching async layout so the background StaticLayout
        // thread never races with SpannableStringBuilder mutations on the UI thread.
        val resolvedContent = if (!highlightQuery.isNullOrBlank()) {
            val ssb = spanned as? SpannableStringBuilder ?: SpannableStringBuilder(spanned)
            val found = applyHighlightSpan(ssb, highlightQuery, initialCharOffset)
            if (found >= 0) targetOffset = found
            ssb
        } else {
            spanned
        }
        content = resolvedContent
        pendingCharOffset = targetOffset
        rebuildLayout(keepOffset = false)
    }

    // ---- Persistent Highlights & Selection Public API (matches WebViewReaderHost) ----

    fun setHighlights(highlights: List<BookHighlight>) {
        chapterHighlights.clear()
        for (hl in highlights) {
            chapterHighlights[hl.id] = hl
        }
        rebuildResolvedHighlights()
        pendingScrollToHighlightId?.let { id ->
            if (scrollToHighlightInternal(id)) {
                pendingScrollToHighlightId = null
            }
        }
        invalidate()
    }

    fun addOrUpdateHighlight(highlight: BookHighlight) {
        chapterHighlights[highlight.id] = highlight
        rebuildResolvedHighlights()
        invalidate()
    }

    fun removeHighlight(id: Long) {
        if (chapterHighlights.remove(id) != null) {
            resolvedHighlights.removeAll { it.id == id }
            invalidate()
        }
    }

    fun scrollToHighlight(id: Long) {
        if (!scrollToHighlightInternal(id)) {
            pendingScrollToHighlightId = id
        }
    }

    private fun scrollToHighlightInternal(id: Long): Boolean {
        val target = resolvedHighlights.firstOrNull { it.id == id } ?: return false
        if (layout == null || layoutPending) {
            pendingCharOffset = target.start
            return false
        }
        jumpToCharOffset(target.start)
        return true
    }

    fun clearSelection() {
        clearSelectionInternal(notify = true)
    }

    fun getSelectedText(): String = if (hasActiveSelection()) cachedSelectedText else ""

    fun hasActiveSelection(): Boolean = selStart >= 0 && selEnd > selStart && selEnd <= content.length

    private fun clearSelectionInternal(notify: Boolean) {
        val had = selStart >= 0 || selEnd >= 0
        selStart = -1
        selEnd = -1
        cachedSelectedText = ""
        draggingHandle = HANDLE_NONE
        startHandlePos[0] = -1f
        startHandlePos[1] = -1f
        endHandlePos[0] = -1f
        endHandlePos[1] = -1f
        if (had) {
            invalidate()
            if (notify) listener?.onSelectionCleared()
        }
    }

    private fun rebuildResolvedHighlights() {
        resolvedHighlights.clear()
        if (chapterHighlights.isEmpty() || content.isEmpty()) return
        val fullText = content.toString()
        for (hl in chapterHighlights.values) {
            val range = resolveHighlightRange(fullText, hl)
            if (range != null && range.second > range.first) {
                resolvedHighlights.add(ResolvedHighlight(hl.id, range.first, range.second, hl.colorKey))
            }
        }
        resolvedHighlights.sortBy { it.start }
    }

    private fun resolveHighlightRange(fullText: String, hl: BookHighlight): Pair<Int, Int>? {
        val q = hl.quoteText
        if (q.isEmpty()) return null
        val textLen = fullText.length
        // 1. Exact offset match (O(1) fast path for same-engine highlights)
        if (hl.startOffset in 0 until textLen && hl.endOffset in (hl.startOffset + 1)..textLen) {
            val slice = fullText.substring(hl.startOffset, hl.endOffset)
            if (slice == q || cleanInlineText(slice) == q) {
                return hl.startOffset to hl.endOffset
            }
        }
        // 2. Context match (prefix + quote + suffix) near stored offset
        val pre = hl.prefixContext
        val suf = hl.suffixContext
        if (pre.isNotEmpty() || suf.isNotEmpty()) {
            val needle = pre + q + suf
            val searchFrom = (hl.startOffset - pre.length - 96).coerceAtLeast(0)
            var idx = fullText.indexOf(needle, searchFrom)
            if (idx < 0) idx = fullText.indexOf(needle)
            if (idx >= 0) {
                val s = idx + pre.length
                return s to (s + q.length).coerceAtMost(textLen)
            }
        }
        // 3. Nearest quote match
        var bestIdx = -1
        var bestDist = Int.MAX_VALUE
        var from = 0
        while (true) {
            val idx = fullText.indexOf(q, from)
            if (idx < 0) break
            val dist = if (hl.startOffset >= 0) abs(idx - hl.startOffset) else idx
            if (dist < bestDist) {
                bestDist = dist
                bestIdx = idx
            }
            from = idx + 1
            if (hl.startOffset < 0) break
        }
        if (bestIdx >= 0) {
            return bestIdx to (bestIdx + q.length).coerceAtMost(textLen)
        }
        return null
    }

    private fun cleanInlineText(s: String): String = s.replace('\uFFFC', ' ').trim()

    private fun extractCleanText(src: CharSequence, start: Int, end: Int): String {
        val s = start.coerceIn(0, src.length)
        val e = end.coerceIn(s, src.length)
        return src.subSequence(s, e).toString().replace('\uFFFC', ' ').trim()
    }

    private fun buildSelectionInfo(start: Int, end: Int): TextSelectionInfo {
        val s = start.coerceIn(0, content.length)
        val e = end.coerceIn(s, content.length)
        val quote = extractCleanText(content, s, e)
        val pre = if (s > 0) extractCleanText(content, (s - CONTEXT_WINDOW).coerceAtLeast(0), s) else ""
        val suf = if (e < content.length) extractCleanText(content, e, (e + CONTEXT_WINDOW).coerceAtMost(content.length)) else ""
        val rect = computeSelectionRect(s, e)
        return TextSelectionInfo(
            quoteText = quote,
            prefixContext = pre,
            suffixContext = suf,
            startOffset = s,
            endOffset = e,
            rect = rect
        )
    }

    private fun findWordBounds(src: CharSequence, offset: Int): Pair<Int, Int> {
        val len = src.length
        if (len == 0) return 0 to 0
        val safe = offset.coerceIn(0, len - 1)
        return try {
            val str = src.toString()
            val bi = BreakIterator.getWordInstance()
            bi.setText(str)
            var s = if (bi.isBoundary(safe)) safe else bi.preceding(safe)
            var e = bi.following(safe)
            if (s == BreakIterator.DONE) s = 0
            if (e == BreakIterator.DONE) e = len
            // Trim whitespace or object replacement glyphs
            while (s < e && (str[s].isWhitespace() || str[s] == '\uFFFC')) s++
            while (e > s && (str[e - 1].isWhitespace() || str[e - 1] == '\uFFFC')) e--
            if (e <= s) expandWordFallback(str, safe) else s to e
        } catch (_: Throwable) {
            expandWordFallback(src.toString(), safe)
        }
    }

    private fun expandWordFallback(str: String, offset: Int): Pair<Int, Int> {
        val len = str.length
        var i = offset.coerceIn(0, (len - 1).coerceAtLeast(0))
        if (str[i].isWhitespace() || str[i] == '\uFFFC') {
            return 0 to 0
        }
        var s = i
        var e = i + 1
        while (s > 0 && isWordChar(str[s - 1])) s--
        while (e < len && isWordChar(str[e])) e++
        return s to e
    }

    private fun isWordChar(c: Char): Boolean = c.isLetterOrDigit() || c == '\'' || c == '\u2019' || c == '-'

    private fun offsetForTouch(viewX: Float, viewY: Float, requireOnText: Boolean): Int {
        val lay = layout ?: return -1
        if (lay.lineCount == 0 || content.isEmpty()) return -1
        val mh = dp(prefs.marginHorizontalDp.toFloat())
        val mv = dp(prefs.marginVerticalDp.toFloat())
        val layoutX = viewX - mh
        val layoutY = if (prefs.continuousScroll) {
            (viewY - mv + scrollOffsetY).toInt()
        } else {
            val slice = pages.getOrNull(currentPage) ?: return -1
            (viewY - mv + slice.topY).toInt()
        }
        if (requireOnText && (layoutY < 0 || layoutY > lay.height)) return -1
        val line = lay.getLineForVertical(layoutY.coerceIn(0, lay.height.coerceAtLeast(1)))
        if (requireOnText) {
            val lineLeft = lay.getLineLeft(line) - dp(6f)
            val lineRight = lay.getLineRight(line) + dp(6f)
            if (layoutX < lineLeft || layoutX > lineRight) return -1
        }
        val raw = lay.getOffsetForHorizontal(line, layoutX).coerceIn(0, content.length)
        return if (requireOnText && raw < content.length && content[raw] == '\uFFFC') -1 else raw
    }

    private fun findHighlightAt(viewX: Float, viewY: Float): HighlightTapInfo? {
        if (resolvedHighlights.isEmpty()) return null
        val lay = layout ?: return null
        if (lay.lineCount == 0) return null
        val mh = dp(prefs.marginHorizontalDp.toFloat())
        val mv = dp(prefs.marginVerticalDp.toFloat())
        val layoutX = viewX - mh
        val layoutY = if (prefs.continuousScroll) {
            (viewY - mv + scrollOffsetY).toInt()
        } else {
            val slice = pages.getOrNull(currentPage) ?: return null
            (viewY - mv + slice.topY).toInt()
        }
        if (layoutY < 0 || layoutY > lay.height) return null
        val line = lay.getLineForVertical(layoutY.coerceIn(0, lay.height.coerceAtLeast(1)))
        val slack = dp(6f)
        if (layoutX < lay.getLineLeft(line) - slack || layoutX > lay.getLineRight(line) + slack) return null
        val offset = lay.getOffsetForHorizontal(line, layoutX)
        val hit = resolvedHighlights.firstOrNull { offset in it.start..it.end } ?: return null
        return HighlightTapInfo(hit.id, computeSelectionRect(hit.start, hit.end))
    }

    private fun computeSelectionRect(start: Int, end: Int): RectF {
        val lay = layout ?: return RectF(0f, 0f, 0f, 0f)
        val w = width.toFloat().coerceAtLeast(1f)
        val h = height.toFloat().coerceAtLeast(1f)
        if (lay.lineCount == 0 || end <= start) return RectF(w * 0.5f, h * 0.5f, w * 0.5f, h * 0.5f)
        val mh = dp(prefs.marginHorizontalDp.toFloat())
        val mv = dp(prefs.marginVerticalDp.toFloat())
        val visTop = if (prefs.continuousScroll) scrollOffsetY else (pages.getOrNull(currentPage)?.topY?.toFloat() ?: 0f)
        val visBottom = if (prefs.continuousScroll) scrollOffsetY + (h - mv * 2f) else (pages.getOrNull(currentPage)?.bottomY?.toFloat() ?: h)
        val startLine = lay.getLineForOffset(start.coerceIn(0, content.length))
        val endLine = lay.getLineForOffset((end - 1).coerceIn(0, content.length))
        var minL = Float.MAX_VALUE
        var maxR = 0f
        var minT = Float.MAX_VALUE
        var maxB = 0f
        for (line in startLine..endLine) {
            val lTop = lay.getLineTop(line).toFloat()
            val lBot = (lay.getLineBaseline(line) + lay.getLineDescent(line)).coerceAtMost(lay.getLineBottom(line)).toFloat()
            if (lBot < visTop || lTop > visBottom) continue
            val ls = lay.getLineStart(line)
            val le = lay.getLineVisibleEnd(line).coerceAtLeast(ls)
            val segS = max(start, ls).coerceIn(ls, le)
            val segE = min(end, le).coerceIn(segS, le)
            val x1 = lay.getPrimaryHorizontal(segS)
            val x2 = if (segE >= le) lay.getLineRight(line) else lay.getPrimaryHorizontal(segE)
            val left = min(x1, x2) + mh
            val right = max(x1, x2) + mh
            val top = mv + lTop - visTop
            val bottom = mv + lBot - visTop
            if (left < minL) minL = left
            if (right > maxR) maxR = right
            if (top < minT) minT = top
            if (bottom > maxB) maxB = bottom
        }
        if (minL == Float.MAX_VALUE) {
            return RectF(w * 0.25f, h * 0.45f, w * 0.75f, h * 0.55f)
        }
        val clampedL = minL.coerceIn(0f, w)
        val clampedR = maxR.coerceIn(clampedL, w)
        val clampedT = minT.coerceIn(0f, h)
        val clampedB = maxB.coerceIn(clampedT, h)
        return RectF(clampedL, clampedT, clampedR, clampedB)
    }

    private fun hitTestHandle(x: Float, y: Float): Int {
        if (!hasActiveSelection()) return HANDLE_NONE
        val dStart = if (startHandlePos[0] >= 0f) hypot(x - startHandlePos[0], y - (startHandlePos[1] + handleRadius)) else Float.MAX_VALUE
        val dEnd = if (endHandlePos[0] >= 0f) hypot(x - endHandlePos[0], y - (endHandlePos[1] + handleRadius)) else Float.MAX_VALUE
        if (dStart <= handleHitRadius || dEnd <= handleHitRadius) {
            return if (dStart <= dEnd) HANDLE_START else HANDLE_END
        }
        return HANDLE_NONE
    }

    fun applyStyleChanges(preserveReadingPosition: Boolean = true) {
        if (preserveReadingPosition) {
            pendingCharOffset = currentCharOffset()
        }
        rebuildLayout(keepOffset = true)
    }

    private fun applyHighlightSpan(ssb: SpannableStringBuilder, query: String, nearOffset: Int): Int {
        activeHighlightSpan?.let { ssb.removeSpan(it) }
        val text = ssb.toString()
        val searchFrom = (nearOffset - 32).coerceAtLeast(0)
        var idx = text.indexOf(query, searchFrom, ignoreCase = true)
        if (idx < 0) idx = text.indexOf(query, 0, ignoreCase = true)
        if (idx >= 0) {
            val theme = prefs.effectiveTheme(context)
            val span = BackgroundColorSpan(
                Color.argb(115, Color.red(theme.accent), Color.green(theme.accent), Color.blue(theme.accent))
            )
            ssb.setSpan(span, idx, (idx + query.length).coerceAtMost(ssb.length), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            activeHighlightSpan = span
        }
        return idx
    }

    /** Highlights a searched query near [nearOffset] and jumps directly to it. */
    fun highlightSearchMatch(query: String, nearOffset: Int) {
        if (query.isBlank()) return
        val ssb = content as? SpannableStringBuilder ?: SpannableStringBuilder(content).also { content = it }
        val idx = applyHighlightSpan(ssb, query, nearOffset)
        if (idx >= 0) {
            // When buildLayoutOffThread wrapped content in a SpannableString copy (for TextLineSpacingSpan),
            // mutating ssb alone does not update layout.text — rebuild so the highlight renders.
            if (layoutPending || layout?.text !== ssb) {
                pendingCharOffset = idx
                rebuildLayout(keepOffset = false)
            } else {
                jumpToCharOffset(idx)
            }
        }
    }

    fun jumpToCharOffset(charOffset: Int) {
        pendingCharOffset = charOffset.coerceIn(0, content.length)
        val lay = layout ?: return
        if (lay.lineCount == 0) return
        val targetLine = lay.getLineForOffset(pendingCharOffset)
        if (prefs.continuousScroll) {
            scrollOffsetY = lay.getLineTop(targetLine).toFloat().coerceIn(0f, getMaxScrollY())
        } else {
            val found = findPageForLine(targetLine)
            currentPage = found
        }
        prevPageForAnim = -1
        animProgress = 1f
        invalidate()
        notifyPosition()
    }

    /** Returns plain text starting from the current visible position for offline Read Aloud (TTS). */
    fun getPlainTextFromCurrentPosition(): String {
        val start = currentCharOffset().coerceIn(0, content.length)
        return content.subSequence(start, content.length).toString().replace('\uFFFC', ' ').trim()
    }

    fun setAutoScroll(enabled: Boolean) {
        autoScrollActive = enabled
        removeCallbacks(autoScrollRunnable)
        if (enabled) {
            if (!prefs.continuousScroll) {
                prefs.continuousScroll = true
                applyStyleChanges(true)
            }
            lastAutoFrameMs = SystemClock.uptimeMillis()
            postOnAnimation(autoScrollRunnable)
        }
    }

    fun isAutoScrolling(): Boolean = autoScrollActive

    fun currentCharOffset(): Int {
        val lay = layout ?: return pendingCharOffset.coerceIn(0, content.length)
        if (lay.lineCount == 0) return 0
        if (prefs.continuousScroll) {
            val topLine = lay.getLineForVertical(scrollOffsetY.toInt().coerceAtLeast(0))
            return lay.getLineStart(topLine).coerceIn(0, content.length)
        }
        val slice = pages.getOrNull(currentPage) ?: return 0
        return lay.getLineStart(slice.startLine).coerceIn(0, content.length)
    }

    fun currentPageIndex(): Int = currentPage
    fun pageCount(): Int = pages.size.coerceAtLeast(1)

    fun seekToFraction(fraction: Float) {
        clearSelectionInternal(notify = true)
        val f = fraction.coerceIn(0f, 1f)
        pageAnimator?.cancel()
        prevPageForAnim = -1
        animProgress = 1f
        if (prefs.continuousScroll) {
            scrollOffsetY = getMaxScrollY() * f
            invalidate()
        } else if (pages.isNotEmpty()) {
            currentPage = kotlin.math.round((pages.size - 1) * f).toInt().coerceIn(0, pages.lastIndex)
            invalidate()
        }
        notifyPosition()
    }

    fun nextPage(): Boolean {
        clearSelectionInternal(notify = true)
        if (prefs.continuousScroll) {
            val step = (height - dp(prefs.marginVerticalDp * 2f)).coerceAtLeast(120f) * 0.88f
            val maxS = getMaxScrollY()
            if (scrollOffsetY >= maxS - 4f) {
                listener?.onRequestNextChapter()
                return true
            }
            scrollOffsetY = (scrollOffsetY + step).coerceAtMost(maxS)
            invalidate()
            notifyPosition()
            return true
        }
        if (currentPage < pages.lastIndex) {
            val old = currentPage
            currentPage++
            startPageTransition(old, direction = 1, startProgress = 0f)
            notifyPosition()
            return true
        } else {
            listener?.onRequestNextChapter()
            return true
        }
    }

    fun prevPage(): Boolean {
        clearSelectionInternal(notify = true)
        if (prefs.continuousScroll) {
            val step = (height - dp(prefs.marginVerticalDp * 2f)).coerceAtLeast(120f) * 0.88f
            if (scrollOffsetY <= 4f) {
                listener?.onRequestPrevChapter()
                return true
            }
            scrollOffsetY = (scrollOffsetY - step).coerceAtLeast(0f)
            invalidate()
            notifyPosition()
            return true
        }
        if (currentPage > 0) {
            val old = currentPage
            currentPage--
            startPageTransition(old, direction = -1, startProgress = 0f)
            notifyPosition()
            return true
        } else {
            listener?.onRequestPrevChapter()
            return true
        }
    }

    private fun prepareTransitionBitmaps(fromPageIdx: Int, toPageIdx: Int): Boolean {
        val lay = layout ?: return false
        val fromSlice = pages.getOrNull(fromPageIdx) ?: return false
        val toSlice = pages.getOrNull(toPageIdx) ?: return false
        if (width <= 0 || height <= 0) return false

        val fromBmp = ensureTransitionBuffer(isFrom = true, width, height) ?: return false
        val toBmp = ensureTransitionBuffer(isFrom = false, width, height) ?: return false
        val fromCanvas = animFromCanvas ?: return false
        val toCanvas = animToCanvas ?: return false

        val bg = prefs.effectiveTheme(context).bg
        val mh = dp(prefs.marginHorizontalDp.toFloat())
        val mv = dp(prefs.marginVerticalDp.toFloat())
        fromBmp.eraseColor(bg)
        drawPageSlice(fromCanvas, lay, fromSlice, mh, mv, 255)
        toBmp.eraseColor(bg)
        drawPageSlice(toCanvas, lay, toSlice, mh, mv, 255)
        return true
    }

    private fun startPageTransition(oldPage: Int, direction: Int, startProgress: Float, reusePreparedBitmaps: Boolean = false) {
        pageAnimator?.cancel()
        val mode = if (prefs.lowRamMode) PageTurnMode.INSTANT else prefs.pageTurnMode
        if (mode == PageTurnMode.INSTANT || width <= 0 || height <= 0) {
            prevPageForAnim = -1
            animProgress = 1f
            invalidate()
            return
        }
        if (!reusePreparedBitmaps) {
            if (!prepareTransitionBitmaps(oldPage, currentPage)) {
                prevPageForAnim = -1
                animProgress = 1f
                invalidate()
                return
            }
        }

        prevPageForAnim = oldPage
        animDirection = direction
        animProgress = startProgress.coerceIn(0f, 1f)
        val remaining = (1f - animProgress).coerceAtLeast(0.15f)
        val baseDur = if (mode == PageTurnMode.SLIDE) 170L else 140L
        pageAnimator = ValueAnimator.ofFloat(animProgress, 1f).apply {
            duration = (baseDur * remaining).toLong().coerceIn(55L, baseDur)
            interpolator = DecelerateInterpolator(1.7f)
            addUpdateListener {
                animProgress = it.animatedValue as Float
                if (animProgress >= 1f) prevPageForAnim = -1
                invalidate()
            }
            start()
        }
    }

    private fun animateDragSnapBack() {
        pageAnimator?.cancel()
        val startX = dragOffsetX
        pageAnimator = ValueAnimator.ofFloat(startX, 0f).apply {
            duration = 135L
            interpolator = DecelerateInterpolator(1.6f)
            addUpdateListener {
                dragOffsetX = it.animatedValue as Float
                if (abs(dragOffsetX) < 1f) {
                    dragOffsetX = 0f
                    isDraggingPage = false
                    dragTargetDirection = 0
                }
                invalidate()
            }
            start()
        }
    }

    private fun ensureTransitionBuffer(isFrom: Boolean, w: Int, h: Int): Bitmap? {
        val existing = if (isFrom) animFromBmp else animToBmp
        val cfg = if (prefs.lowRamMode) Bitmap.Config.RGB_565 else Bitmap.Config.ARGB_8888
        if (existing != null && !existing.isRecycled && existing.width == w && existing.height == h && existing.config == cfg) {
            return existing
        }
        existing?.recycle()
        val created = try {
            Bitmap.createBitmap(w, h, cfg)
        } catch (_: Throwable) {
            null
        }
        if (isFrom) {
            animFromBmp = created
            animFromCanvas = created?.let { Canvas(it) }
        } else {
            animToBmp = created
            animToCanvas = created?.let { Canvas(it) }
        }
        return created
    }

    private fun releaseTransitionBuffers() {
        animFromBmp?.recycle()
        animToBmp?.recycle()
        animFromBmp = null
        animToBmp = null
        animFromCanvas = null
        animToCanvas = null
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0 && (w != oldw || h != oldh)) {
            if (layout != null) pendingCharOffset = currentCharOffset()
            rebuildLayout(keepOffset = true)
        }
    }

    private fun rebuildLayout(keepOffset: Boolean) {
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return

        val theme = prefs.effectiveTheme(context)
        setBackgroundColor(theme.bg)
        val marginH = dp(prefs.marginHorizontalDp.toFloat()).toInt()
        val marginV = dp(prefs.marginVerticalDp.toFloat()).toInt()
        val contentW = (w - marginH * 2).coerceAtLeast(100)
        val contentH = (h - marginV * 2).coerceAtLeast(100)

        val paintCopy = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = theme.text
            textSize = sp(prefs.fontSizeSp)
            typeface = resolveTypeface()
            isFakeBoldText = prefs.boldText
        }
        textPaint.set(paintCopy)

        val spacingMult = prefs.lineSpacingMult
        val lowRam = prefs.lowRamMode
        val justify = prefs.justifyText
        val textSnapshot = content
        val gen = layoutGeneration.incrementAndGet()

        // Very short chapters build in < 2ms inline with zero async flicker
        if (textSnapshot.length < 2500) {
            layoutPending = false
            val res = computeLayout(textSnapshot, paintCopy, contentW, contentH, spacingMult, lowRam, justify, theme.bg)
            applyLayoutResult(res, gen)
            return
        }

        // Larger chapters build off the UI thread so sliders, rotations & chapter turns stay 60-120fps!
        layoutPending = true
        PaperlightApp.instance.layoutExecutor.execute {
            if (layoutGeneration.get() != gen) return@execute
            val res = computeLayout(textSnapshot, paintCopy, contentW, contentH, spacingMult, lowRam, justify, theme.bg)
            if (layoutGeneration.get() != gen) return@execute
            post { applyLayoutResult(res, gen) }
        }
    }

    private fun computeLayout(
        text: CharSequence,
        paint: TextPaint,
        contentW: Int,
        contentH: Int,
        spacingMult: Float,
        lowRam: Boolean,
        justify: Boolean,
        themeBg: Int
    ): LayoutResult {
        // Use native StaticLayout line spacing for all text-only chapters (fastest C++ path, zero span copy).
        // Only engage TextLineSpacingSpan when a chapter contains tall/visual ReplacementSpans (images/rules),
        // preventing lineSpacingMult from adding huge blank padding beneath inline illustrations.
        val spanned = text as? Spanned
        val repSpans = spanned?.getSpans(0, spanned.length, ReplacementSpan::class.java)
        val hasVisualReplacementSpan = repSpans != null && repSpans.any { it !is HtmlLiteParser.ParagraphGapSpan }
        val useCustomLineSpacing = hasVisualReplacementSpan && spacingMult != 1f

        val layoutText: CharSequence = if (useCustomLineSpacing && spanned != null && repSpans != null) {
            val repStarts = IntArray(repSpans.size)
            val repEnds = IntArray(repSpans.size)
            for (k in repSpans.indices) {
                repStarts[k] = spanned.getSpanStart(repSpans[k])
                repEnds[k] = spanned.getSpanEnd(repSpans[k])
            }
            val relSpans = spanned.getSpans(0, spanned.length, RelativeSizeSpan::class.java)
            val relStarts = IntArray(relSpans.size)
            val relEnds = IntArray(relSpans.size)
            val relFactors = FloatArray(relSpans.size)
            for (k in relSpans.indices) {
                relStarts[k] = spanned.getSpanStart(relSpans[k])
                relEnds[k] = spanned.getSpanEnd(relSpans[k])
                relFactors[k] = relSpans[k].sizeChange
            }
            val baseFm = paint.fontMetricsInt
            SpannableString(text).apply {
                setSpan(
                    TextLineSpacingSpan(
                        mult = spacingMult,
                        baseAscent = baseFm.ascent,
                        baseDescent = baseFm.descent,
                        baseTop = baseFm.top,
                        baseBottom = baseFm.bottom,
                        repStarts = repStarts,
                        repEnds = repEnds,
                        relStarts = relStarts,
                        relEnds = relEnds,
                        relFactors = relFactors
                    ),
                    0, length, Spannable.SPAN_INCLUSIVE_INCLUSIVE
                )
            }
        } else {
            text
        }
        val nativeMult = if (useCustomLineSpacing) 1f else spacingMult

        val builtLayout = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val builder = StaticLayout.Builder.obtain(layoutText, 0, layoutText.length, paint, contentW)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setLineSpacing(0f, nativeMult)
                .setIncludePad(false)
                .setBreakStrategy(
                    if (!lowRam) Layout.BREAK_STRATEGY_HIGH_QUALITY
                    else Layout.BREAK_STRATEGY_SIMPLE
                )
                .setHyphenationFrequency(
                    if (!lowRam) Layout.HYPHENATION_FREQUENCY_NORMAL
                    else Layout.HYPHENATION_FREQUENCY_NONE
                )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && justify) {
                builder.setJustificationMode(Layout.JUSTIFICATION_MODE_INTER_WORD)
            }
            builder.build()
        } else {
            @Suppress("DEPRECATION")
            StaticLayout(layoutText, paint, contentW, Layout.Alignment.ALIGN_NORMAL, nativeMult, 0f, false)
        }

        val pageList = paginateLayout(builtLayout, contentH)
        return LayoutResult(builtLayout, pageList, contentW, contentH, themeBg)
    }

    /**
     * Allocation-free, idempotent LineHeightSpan.
     * Always computes metrics from the immutable base FontMetricsInt snapshot instead of mutating
     * the incoming `fm` relatively — Android's StaticLayout reuses the same `fm` instance across
     * lines inside a paragraph, which otherwise causes line height to compound exponentially.
     */
    private class TextLineSpacingSpan(
        private val mult: Float,
        private val baseAscent: Int,
        private val baseDescent: Int,
        private val baseTop: Int,
        private val baseBottom: Int,
        private val repStarts: IntArray,
        private val repEnds: IntArray,
        private val relStarts: IntArray,
        private val relEnds: IntArray,
        private val relFactors: FloatArray
    ) : LineHeightSpan {
        override fun chooseHeight(
            text: CharSequence,
            start: Int,
            end: Int,
            spanstartv: Int,
            lineHeight: Int,
            fm: Paint.FontMetricsInt
        ) {
            if (end <= start) return
            // Skip lines containing any ReplacementSpan (images, rules, paragraph gaps) without allocating
            for (k in repStarts.indices) {
                if (repStarts[k] < end && repEnds[k] > start) return
            }
            var maxScale = 1f
            for (k in relStarts.indices) {
                if (relStarts[k] < end && relEnds[k] > start) {
                    val f = relFactors[k]
                    if (f > maxScale) maxScale = f
                }
            }
            val origAsc = (baseAscent * maxScale).toInt()
            val origDesc = (baseDescent * maxScale).toInt()
            val origTop = (baseTop * maxScale).toInt()
            val origBot = (baseBottom * maxScale).toInt()
            val origH = origDesc - origAsc
            if (origH <= 0) return
            val extra = ((origH * (mult - 1f)) + 0.5f).toInt()
            fm.ascent = origAsc
            fm.top = origTop
            fm.descent = (origDesc + extra).coerceAtLeast(origAsc + 1)
            fm.bottom = (origBot + extra).coerceAtLeast(origTop + 1)
        }
    }

    private fun applyLayoutResult(res: LayoutResult, gen: Int) {
        if (layoutGeneration.get() != gen) return
        layoutPending = false
        setBackgroundColor(res.themeBg)
        layout = res.layout
        lastContentWidth = res.contentWidth
        lastContentHeight = res.contentHeight
        pages.clear()
        pages.addAll(res.pages)

        // Restore reading position accurately by char offset
        val lay = res.layout
        if (lay.lineCount > 0) {
            if (pendingCharOffset == Int.MAX_VALUE) {
                currentPage = pages.lastIndex.coerceAtLeast(0)
                scrollOffsetY = getMaxScrollY()
            } else {
                val safeChar = pendingCharOffset.coerceIn(0, content.length)
                val targetLine = lay.getLineForOffset(safeChar)
                if (prefs.continuousScroll) {
                    scrollOffsetY = lay.getLineTop(targetLine).toFloat().coerceIn(0f, getMaxScrollY())
                } else {
                    currentPage = findPageForLine(targetLine)
                }
            }
        } else {
            currentPage = 0
            scrollOffsetY = 0f
        }
        prevPageForAnim = -1
        animProgress = 1f
        isDraggingPage = false
        dragOffsetX = 0f
        rebuildResolvedHighlights()
        pendingScrollToHighlightId?.let { id ->
            pendingScrollToHighlightId = null
            if (scrollToHighlightInternal(id)) return
        }
        invalidate()
        notifyPosition()
    }

    /** Fast O(pages) vertical pagination using StaticLayout.getLineForVertical(). */
    private fun paginateLayout(lay: StaticLayout, contentH: Int): ArrayList<PageSlice> {
        val result = ArrayList<PageSlice>(32)
        val totalLines = lay.lineCount
        if (totalLines == 0) {
            result.add(PageSlice(0, 0, 0, contentH))
            return result
        }
        var startLine = 0
        while (startLine < totalLines) {
            val pageTop = lay.getLineTop(startLine)
            val targetBottom = pageTop + contentH
            var candidate = lay.getLineForVertical(targetBottom).coerceIn(startLine, totalLines - 1)
            // Back off if candidate's bottom exceeds targetBottom
            while (candidate > startLine && lay.getLineBottom(candidate) > targetBottom) {
                candidate--
            }
            // Advance if next line still fits
            while (candidate + 1 < totalLines && lay.getLineBottom(candidate + 1) <= targetBottom) {
                candidate++
            }
            val lastLine = candidate.coerceAtLeast(startLine)
            result.add(PageSlice(startLine, lastLine, pageTop, lay.getLineBottom(lastLine)))
            startLine = lastLine + 1
        }
        return result
    }

    /** O(log N) binary search mapping a layout line index to its containing page index. */
    private fun findPageForLine(targetLine: Int): Int {
        var lo = 0
        var hi = pages.lastIndex
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val s = pages[mid]
            when {
                targetLine < s.startLine -> hi = mid - 1
                targetLine > s.endLine -> lo = mid + 1
                else -> return mid
            }
        }
        return 0
    }

    private fun resolveTypeface(): Typeface {
        if (prefs.useBookEmbeddedFonts && bookEmbeddedTypeface != null) {
            return bookEmbeddedTypeface!!
        }
        return when (prefs.fontFamily) {
            FontFamilyOption.BOOK -> bookEmbeddedTypeface ?: Typeface.SERIF
            FontFamilyOption.SERIF -> Typeface.SERIF
            FontFamilyOption.SANS -> Typeface.SANS_SERIF
            FontFamilyOption.CONDENSED -> Typeface.create("sans-serif-condensed", Typeface.NORMAL)
            FontFamilyOption.MONO -> Typeface.MONOSPACE
            FontFamilyOption.GARAMOND,
            FontFamilyOption.BASKERVILLE,
            FontFamilyOption.LORA,
            FontFamilyOption.CRIMSON -> BundledFonts.getTypeface(context, prefs.fontFamily) ?: Typeface.SERIF
            FontFamilyOption.CUSTOM -> {
                val p = prefs.customFontPath
                if (!p.isNullOrEmpty()) {
                    val f = java.io.File(p)
                    val mod = f.lastModified()
                    val len = f.length()
                    if (p == cachedCustomFontPath && mod == cachedCustomFontModMs && len == cachedCustomFontSize && cachedCustomTypeface != null) {
                        return cachedCustomTypeface!!
                    }
                    try {
                        val tf = Typeface.createFromFile(f)
                        cachedCustomFontPath = p
                        cachedCustomFontModMs = mod
                        cachedCustomFontSize = len
                        cachedCustomTypeface = tf
                        tf
                    } catch (_: Throwable) {
                        Typeface.SERIF
                    }
                } else Typeface.SERIF
            }
        }
    }

    private fun getMaxScrollY(): Float {
        val lay = layout ?: return 0f
        val contentH = (height - dp(prefs.marginVerticalDp * 2f)).coerceAtLeast(1f)
        return (lay.height - contentH).coerceAtLeast(0f)
    }

    private fun notifyPositionThrottled() {
        val now = SystemClock.uptimeMillis()
        if (now - lastScrollNotifyMs >= 140L) {
            lastScrollNotifyMs = now
            notifyPosition()
        }
    }

    private fun notifyPosition() {
        lastScrollNotifyMs = SystemClock.uptimeMillis()
        listener?.onPositionChanged(
            charOffset = currentCharOffset(),
            chapterCharLength = content.length.coerceAtLeast(1),
            pageIndex = currentPage,
            pageCount = pages.size.coerceAtLeast(1)
        )
    }

    override fun computeScroll() {
        if (prefs.continuousScroll && scroller.computeScrollOffset()) {
            val next = scroller.currY.toFloat().coerceIn(0f, getMaxScrollY())
            if (next != scrollOffsetY) {
                scrollOffsetY = next
                postInvalidateOnAnimation()
                notifyPositionThrottled()
            } else if (scroller.isFinished) {
                notifyPosition()
            }
        }
    }

    private fun drawPageShadow(canvas: Canvas, edgeX: Float) {
        val sw = dp(12f).toInt().coerceAtLeast(8)
        if (shadowShaderWidth != sw) {
            shadowShaderWidth = sw
            shadowPaint.shader = LinearGradient(
                0f, 0f, sw.toFloat(), 0f,
                Color.argb(46, 0, 0, 0), Color.TRANSPARENT,
                Shader.TileMode.CLAMP
            )
        }
        canvas.save()
        canvas.translate(edgeX, 0f)
        canvas.drawRect(0f, 0f, sw.toFloat(), height.toFloat(), shadowPaint)
        canvas.restore()
    }

    override fun onDraw(canvas: Canvas) {
        val lay = layout ?: return
        val marginH = dp(prefs.marginHorizontalDp.toFloat())
        val marginV = dp(prefs.marginVerticalDp.toFloat())

        if (prefs.continuousScroll) {
            val visTop = scrollOffsetY.toInt()
            val visBottom = (scrollOffsetY + height - marginV * 2f).toInt()
            canvas.save()
            canvas.clipRect(0f, marginV, width.toFloat(), height - marginV)
            canvas.translate(marginH, marginV - scrollOffsetY)
            drawHighlightLayers(canvas, lay, visTop, visBottom)
            lay.draw(canvas)
            canvas.restore()
            drawSelectionHandles(canvas, lay, marginH, marginV, scrollOffsetY, visTop, visBottom)
            return
        }

        // Interactive 1:1 finger drag in paginated mode
        if (isDraggingPage && dragHasAdjacentPage) {
            val fBmp = animFromBmp
            val tBmp = animToBmp
            if (fBmp != null && !fBmp.isRecycled && tBmp != null && !tBmp.isRecycled) {
                animPaint.alpha = 255
                if (dragTargetDirection == 1) {
                    // Dragging left toward next page
                    canvas.drawBitmap(tBmp, 0f, 0f, animPaint)
                    canvas.drawBitmap(fBmp, dragOffsetX, 0f, animPaint)
                    drawPageShadow(canvas, width + dragOffsetX)
                } else {
                    // Dragging right toward previous page
                    canvas.drawBitmap(fBmp, 0f, 0f, animPaint)
                    val toX = -width + dragOffsetX
                    canvas.drawBitmap(tBmp, toX, 0f, animPaint)
                    drawPageShadow(canvas, toX + width)
                }
                return
            }
        }

        val curSlice = pages.getOrNull(currentPage) ?: return
        val mode = prefs.pageTurnMode
        if (prevPageForAnim >= 0 && animProgress < 1f && mode != PageTurnMode.INSTANT) {
            val fBmp = animFromBmp
            val tBmp = animToBmp
            if (fBmp != null && !fBmp.isRecycled && tBmp != null && !tBmp.isRecycled) {
                if (mode == PageTurnMode.SLIDE) {
                    animPaint.alpha = 255
                    if (animDirection == 1) {
                        val shift = width * animProgress
                        canvas.drawBitmap(tBmp, 0f, 0f, animPaint)
                        canvas.drawBitmap(fBmp, -shift, 0f, animPaint)
                        drawPageShadow(canvas, width - shift)
                    } else {
                        val shift = -width * (1f - animProgress)
                        canvas.drawBitmap(fBmp, 0f, 0f, animPaint)
                        canvas.drawBitmap(tBmp, shift, 0f, animPaint)
                        drawPageShadow(canvas, shift + width)
                    }
                    return
                } else if (mode == PageTurnMode.FADE) {
                    animPaint.alpha = 255
                    canvas.drawBitmap(fBmp, 0f, 0f, animPaint)
                    animPaint.alpha = (255 * animProgress).toInt().coerceIn(0, 255)
                    canvas.drawBitmap(tBmp, 0f, 0f, animPaint)
                    animPaint.alpha = 255
                    return
                }
            }
        }
        drawPageSlice(canvas, lay, curSlice, marginH, marginV, 255, drawHandles = true)
    }

    private fun drawPageSlice(
        canvas: Canvas, lay: StaticLayout, slice: PageSlice,
        xOffset: Float, marginV: Float, alpha: Int, drawHandles: Boolean = false
    ) {
        val sliceH = (slice.bottomY - slice.topY).coerceAtLeast(1)
        val clipBottom = minOf(marginV + sliceH + 2f, (height - marginV).coerceAtLeast(marginV + 1f))
        val save = if (alpha < 255) {
            canvas.saveLayerAlpha(xOffset - 4f, marginV, xOffset + lastContentWidth + 4f, clipBottom + 2f, alpha)
        } else {
            canvas.save()
        }
        canvas.clipRect(xOffset - 4f, marginV, xOffset + lastContentWidth + 4f, clipBottom)
        canvas.translate(xOffset, marginV - slice.topY)
        drawHighlightLayers(canvas, lay, slice.topY, slice.bottomY)
        lay.draw(canvas)
        canvas.restoreToCount(save)
        if (drawHandles) {
            drawSelectionHandles(canvas, lay, xOffset, marginV, slice.topY.toFloat(), slice.topY, slice.bottomY)
        }
    }

    /**
     * Draws persistent user highlights and active selection behind text lines in layout coords.
     * Uses tight baseline+descent bounds so lineSpacingMult never stretches highlights vertically.
     */
    private fun drawHighlightLayers(canvas: Canvas, lay: StaticLayout, visTop: Int, visBottom: Int) {
        if (lay.lineCount == 0) return
        val firstLine = lay.getLineForVertical(visTop.coerceAtLeast(0))
        val lastLine = lay.getLineForVertical(visBottom.coerceAtLeast(0))
        val theme = prefs.effectiveTheme(context)
        if (resolvedHighlights.isNotEmpty()) {
            val alpha = if (theme.isDark) 148 else 158
            for (i in 0 until resolvedHighlights.size) {
                val hl = resolvedHighlights[i]
                val sLine = lay.getLineForOffset(hl.start.coerceIn(0, content.length))
                val eLine = lay.getLineForOffset((hl.end - 1).coerceIn(0, content.length))
                if (eLine < firstLine || sLine > lastLine) continue
                val hc = HighlightColor.fromKey(hl.colorKey)
                val base = try {
                    Color.parseColor(if (theme.isDark) hc.darkColorHex else hc.colorHex)
                } catch (_: Throwable) {
                    Color.parseColor("#FFE066")
                }
                highlightPaint.color = Color.argb(alpha, Color.red(base), Color.green(base), Color.blue(base))
                drawRangeRects(canvas, lay, hl.start, hl.end, max(sLine, firstLine), min(eLine, lastLine))
            }
        }
        if (hasActiveSelection()) {
            val sLine = lay.getLineForOffset(selStart)
            val eLine = lay.getLineForOffset((selEnd - 1).coerceAtLeast(selStart))
            if (eLine >= firstLine && sLine <= lastLine) {
                val acc = theme.accent
                highlightPaint.color = Color.argb(82, Color.red(acc), Color.green(acc), Color.blue(acc))
                drawRangeRects(canvas, lay, selStart, selEnd, max(sLine, firstLine), min(eLine, lastLine))
            }
        }
    }

    private fun drawRangeRects(
        canvas: Canvas,
        lay: StaticLayout,
        rangeStart: Int,
        rangeEnd: Int,
        fromLine: Int,
        toLine: Int
    ) {
        val len = content.length
        for (line in fromLine..toLine) {
            val ls = lay.getLineStart(line)
            val le = lay.getLineVisibleEnd(line).coerceAtLeast(ls)
            val segS = max(rangeStart, ls).coerceIn(ls, le)
            val segE = min(rangeEnd, le).coerceIn(segS, le)
            if (segE <= segS) continue
            // Skip pure inline image placeholder lines so highlight bands never paint behind images.
            if (segE - segS == 1 && segS < len && content[segS] == '\uFFFC') continue
            val x1 = lay.getPrimaryHorizontal(segS)
            val x2 = if (segE >= le) lay.getLineRight(line) else lay.getPrimaryHorizontal(segE)
            val left = min(x1, x2)
            val right = max(x1, x2)
            if (right <= left) continue
            val top = lay.getLineTop(line).toFloat()
            val bottom = (lay.getLineBaseline(line) + lay.getLineDescent(line)).coerceAtMost(lay.getLineBottom(line)).toFloat()
            drawRect.set(left, top, right, bottom)
            canvas.drawRoundRect(drawRect, highlightCornerRadius, highlightCornerRadius, highlightPaint)
        }
    }

    private fun drawSelectionHandles(
        canvas: Canvas,
        lay: StaticLayout,
        xOffset: Float,
        marginV: Float,
        scrollTopY: Float,
        visTop: Int,
        visBottom: Int
    ) {
        startHandlePos[0] = -1f
        startHandlePos[1] = -1f
        endHandlePos[0] = -1f
        endHandlePos[1] = -1f
        if (!hasActiveSelection() || lay.lineCount == 0) return

        val theme = prefs.effectiveTheme(context)
        handlePaint.color = theme.accent
        val stemW = dp(2f)

        val sLine = lay.getLineForOffset(selStart)
        val sTop = lay.getLineTop(sLine)
        val sBot = (lay.getLineBaseline(sLine) + lay.getLineDescent(sLine)).coerceAtMost(lay.getLineBottom(sLine))
        if (sBot >= visTop && sTop <= visBottom) {
            val vx = xOffset + lay.getPrimaryHorizontal(selStart)
            val vyTop = marginV + sTop - scrollTopY
            val vyBot = marginV + sBot - scrollTopY
            startHandlePos[0] = vx
            startHandlePos[1] = vyBot
            canvas.drawRect(vx - stemW * 0.5f, vyTop, vx + stemW * 0.5f, vyBot + handleRadius * 0.5f, handlePaint)
            canvas.drawCircle(vx, vyBot + handleRadius, handleRadius, handlePaint)
            canvas.drawCircle(vx, vyBot + handleRadius, handleRadius, handleStrokePaint)
        }

        val eLine = lay.getLineForOffset((selEnd - 1).coerceAtLeast(selStart))
        val eTop = lay.getLineTop(eLine)
        val eBot = (lay.getLineBaseline(eLine) + lay.getLineDescent(eLine)).coerceAtMost(lay.getLineBottom(eLine))
        if (eBot >= visTop && eTop <= visBottom) {
            val le = lay.getLineVisibleEnd(eLine).coerceAtLeast(lay.getLineStart(eLine))
            val ex = if (selEnd >= le) lay.getLineRight(eLine) else lay.getPrimaryHorizontal(selEnd)
            val vx = xOffset + ex
            val vyTop = marginV + eTop - scrollTopY
            val vyBot = marginV + eBot - scrollTopY
            endHandlePos[0] = vx
            endHandlePos[1] = vyBot
            canvas.drawRect(vx - stemW * 0.5f, vyTop, vx + stemW * 0.5f, vyBot + handleRadius * 0.5f, handlePaint)
            canvas.drawCircle(vx, vyBot + handleRadius, handleRadius, handlePaint)
            canvas.drawCircle(vx, vyBot + handleRadius, handleRadius, handleStrokePaint)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (velocityTracker == null) velocityTracker = VelocityTracker.obtain()
        velocityTracker?.addMovement(event)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!scroller.isFinished) scroller.abortAnimation()
                downX = event.x
                downY = event.y
                lastX = event.x
                lastY = event.y
                isDraggingBrightness = false
                isScrollingVertically = false
                isDraggingPage = false
                dragOffsetX = 0f
                dragTargetDirection = 0
                dragHasAdjacentPage = false
                ignoreNextTapUp = false
                selectionActiveAtDown = hasActiveSelection()
                draggingHandle = hitTestHandle(event.x, event.y)
                if (draggingHandle != HANDLE_NONE) {
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
                gestureDetector.onTouchEvent(event)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (draggingHandle != HANDLE_NONE) {
                    val offset = offsetForTouch(event.x, event.y - handleRadius * 1.4f, requireOnText = false)
                    if (offset >= 0 && content.isNotEmpty()) {
                        if (draggingHandle == HANDLE_START) {
                            if (offset < selEnd) {
                                selStart = offset
                            } else if (offset > selEnd) {
                                selStart = selEnd
                                selEnd = offset.coerceAtMost(content.length)
                                draggingHandle = HANDLE_END
                            }
                        } else {
                            if (offset > selStart) {
                                selEnd = offset.coerceAtMost(content.length)
                            } else if (offset < selStart) {
                                selEnd = selStart
                                selStart = offset.coerceAtLeast(0)
                                draggingHandle = HANDLE_START
                            }
                        }
                        if (selEnd > selStart) {
                            cachedSelectedText = extractCleanText(content, selStart, selEnd)
                            invalidate()
                        }
                    }
                    return true
                }
                val dx = event.x - lastX
                val dy = event.y - lastY
                val totalDx = event.x - downX
                val totalDy = event.y - downY
                lastX = event.x
                lastY = event.y

                // Keep accidental short drags from flipping pages while text is selected
                if (selectionActiveAtDown) {
                    if (abs(totalDx) > touchSlop || abs(totalDy) > touchSlop) {
                        cancelGestureDetector(event)
                    }
                    return true
                }

                // Left-edge vertical drag controls window brightness
                if (!isScrollingVertically && !isDraggingPage && downX < dp(36f) && abs(totalDy) > dp(16f) && abs(totalDy) > abs(totalDx)) {
                    isDraggingBrightness = true
                    cancelGestureDetector(event)
                    listener?.onBrightnessDrag(-dy / (height * 0.7f).coerceAtLeast(200f))
                    return true
                }

                if (prefs.continuousScroll) {
                    if (abs(totalDy) > touchSlop) {
                        isScrollingVertically = true
                        val next = (scrollOffsetY - dy).coerceIn(0f, getMaxScrollY())
                        if (next != scrollOffsetY) {
                            scrollOffsetY = next
                            invalidate()
                            notifyPositionThrottled()
                        }
                        gestureDetector.onTouchEvent(event)
                        return true
                    }
                } else {
                    // Paginated mode: 1:1 interactive horizontal page drag (when Slide mode & not Low-RAM)
                    val interactiveAllowed = !prefs.lowRamMode && prefs.pageTurnMode == PageTurnMode.SLIDE && pages.size > 0
                    if (!isDraggingPage && interactiveAllowed && abs(totalDx) > touchSlop && abs(totalDx) > abs(totalDy) * 1.15f) {
                        val dir = if (totalDx < 0) 1 else -1
                        val targetPage = currentPage + dir
                        isDraggingPage = true
                        dragTargetDirection = dir
                        cancelGestureDetector(event)
                        pageAnimator?.cancel()
                        if (targetPage in pages.indices) {
                            dragHasAdjacentPage = prepareTransitionBitmaps(currentPage, targetPage)
                        } else {
                            dragHasAdjacentPage = false
                        }
                    }
                    if (isDraggingPage) {
                        dragOffsetX = if (dragTargetDirection == 1) {
                            totalDx.coerceIn(-width.toFloat(), 0f)
                        } else {
                            totalDx.coerceIn(0f, width.toFloat())
                        }
                        invalidate()
                        return true
                    }
                }
                gestureDetector.onTouchEvent(event)
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                velocityTracker?.recycle()
                velocityTracker = null
                if (draggingHandle != HANDLE_NONE) {
                    draggingHandle = HANDLE_NONE
                    parent?.requestDisallowInterceptTouchEvent(false)
                    return true
                }
                if (isDraggingPage) {
                    if (dragHasAdjacentPage) {
                        animateDragSnapBack()
                    } else {
                        isDraggingPage = false
                        dragOffsetX = 0f
                        dragTargetDirection = 0
                        invalidate()
                    }
                }
                gestureDetector.onTouchEvent(event)
                isDraggingBrightness = false
                isScrollingVertically = false
                return true
            }
            MotionEvent.ACTION_UP -> {
                velocityTracker?.computeCurrentVelocity(1000)
                val vx = velocityTracker?.xVelocity ?: 0f
                velocityTracker?.recycle()
                velocityTracker = null

                if (draggingHandle != HANDLE_NONE) {
                    draggingHandle = HANDLE_NONE
                    parent?.requestDisallowInterceptTouchEvent(false)
                    if (hasActiveSelection()) {
                        listener?.onTextSelected(buildSelectionInfo(selStart, selEnd))
                    }
                    return true
                }

                if (isDraggingPage) {
                    cancelGestureDetector(event)
                    val threshold = width * 0.20f
                    val shouldCommit = (dragTargetDirection == 1 && (dragOffsetX < -threshold || vx < -500f)) ||
                        (dragTargetDirection == -1 && (dragOffsetX > threshold || vx > 500f))
                    if (shouldCommit) {
                        val targetPage = currentPage + dragTargetDirection
                        isDraggingPage = false
                        if (targetPage in pages.indices && dragHasAdjacentPage) {
                            val old = currentPage
                            val progress = (abs(dragOffsetX) / width.coerceAtLeast(1)).coerceIn(0f, 1f)
                            currentPage = targetPage
                            startPageTransition(old, direction = dragTargetDirection, startProgress = progress, reusePreparedBitmaps = true)
                            notifyPosition()
                        } else {
                            dragOffsetX = 0f
                            if (dragTargetDirection == 1) listener?.onRequestNextChapter()
                            else listener?.onRequestPrevChapter()
                        }
                    } else if (dragHasAdjacentPage) {
                        animateDragSnapBack()
                    } else {
                        isDraggingPage = false
                        dragOffsetX = 0f
                        invalidate()
                    }
                    isDraggingBrightness = false
                    isScrollingVertically = false
                    return true
                }

                gestureDetector.onTouchEvent(event)
                if (isScrollingVertically) notifyPosition()
                isDraggingBrightness = false
                isScrollingVertically = false
                return true
            }
        }
        return gestureDetector.onTouchEvent(event) || super.onTouchEvent(event)
    }

    private fun cancelGestureDetector(event: MotionEvent) {
        val cancel = MotionEvent.obtain(event)
        cancel.action = MotionEvent.ACTION_CANCEL
        gestureDetector.onTouchEvent(cancel)
        cancel.recycle()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        layoutGeneration.incrementAndGet()
        autoScrollActive = false
        removeCallbacks(autoScrollRunnable)
        pageAnimator?.cancel()
        velocityTracker?.recycle()
        velocityTracker = null
        releaseTransitionBuffers()
    }

    companion object {
        private const val HANDLE_NONE = 0
        private const val HANDLE_START = 1
        private const val HANDLE_END = 2
        private const val CONTEXT_WINDOW = 40
    }
}
