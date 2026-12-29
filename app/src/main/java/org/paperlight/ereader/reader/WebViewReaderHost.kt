package org.paperlight.ereader.reader

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONArray
import org.json.JSONObject
import org.paperlight.ereader.data.BookHighlight
import org.paperlight.ereader.data.FontFamilyOption
import org.paperlight.ereader.data.HighlightColor
import org.paperlight.ereader.data.PrefsManager
import java.io.ByteArrayInputStream
import kotlin.math.abs

/**
 * Optional legacy WebView fallback — NEVER instantiated unless the user explicitly selects
 * EngineMode.WEBVIEW in Settings. Keeps low-RAM devices free of Chromium memory overhead
 * under normal Modern Rich reading.
 *
 * Strictly offline (no file/content/network access), with JS-backed persistent `<mark>` highlights,
 * native-handle text selection + suppressed duplicate system ActionMode popup, highlight tap
 * detection, and tap-zone protection matching v1.3.2+.
 */
@SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
class WebViewReaderHost(
    context: Context,
    private val prefs: PrefsManager,
    private val onCenterTap: () -> Unit,
    private val onRequestPrevChapter: () -> Unit,
    private val onRequestNextChapter: () -> Unit
) : WebView(context) {

    var onTextSelected: ((TextSelectionInfo) -> Unit)? = null
    var onSelectionCleared: (() -> Unit)? = null
    var onHighlightTapped: ((HighlightTapInfo) -> Unit)? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val longPressTimeoutMs = ViewConfiguration.getLongPressTimeout().toLong()

    private var downX = 0f
    private var downY = 0f
    private var downTimeMs = 0L
    private var touchMoved = false
    private var selectionAtDown = false
    private var selectionMutatedDuringGesture = false

    @Volatile
    private var released = false

    @Volatile
    private var jsReady = false

    @Volatile
    private var lastSelectedText = ""

    @Volatile
    private var activeSelection = false

    private val chapterHighlights = LinkedHashMap<Long, BookHighlight>()
    private var pendingScrollToHighlightId: Long? = null
    private var lastIsDarkTheme = false
    private var pageDpr = context.resources.displayMetrics.density.coerceAtLeast(1f)

    private val bridge = JsBridge()

    init {
        settings.apply {
            javaScriptEnabled = true
            javaScriptCanOpenWindowsAutomatically = false
            allowFileAccess = false
            allowContentAccess = false
            domStorageEnabled = false
            @Suppress("DEPRECATION")
            databaseEnabled = false
            cacheMode = WebSettings.LOAD_NO_CACHE
            setSupportZoom(false)
            builtInZoomControls = false
            displayZoomControls = false
            blockNetworkLoads = true // Strictly offline
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            mediaPlaybackRequiresUserGesture = true
        }
        isVerticalScrollBarEnabled = false
        isLongClickable = true

        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                // Keep reader strictly offline and prevent navigation away from chapter
                return true
            }

            @Deprecated("Deprecated in Java")
            override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                return true
            }

            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                val scheme = request?.url?.scheme?.lowercase()
                if (scheme == "about" || scheme == "data") {
                    return null
                }
                return WebResourceResponse("text/plain", "UTF-8", ByteArrayInputStream(ByteArray(0)))
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                if (released) return
                jsReady = true
                flushHighlightsToJs()
                pendingScrollToHighlightId?.let { id ->
                    pendingScrollToHighlightId = null
                    dispatchScrollToHighlight(id)
                }
            }
        }

        addJavascriptInterface(bridge, BRIDGE_NAME)

        setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.x
                    downY = ev.y
                    downTimeMs = ev.eventTime
                    touchMoved = false
                    selectionAtDown = activeSelection
                    selectionMutatedDuringGesture = false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!touchMoved) {
                        val dx = abs(ev.x - downX)
                        val dy = abs(ev.y - downY)
                        if (dx > touchSlop || dy > touchSlop) {
                            touchMoved = true
                        }
                    }
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    touchMoved = true
                }
                MotionEvent.ACTION_UP -> {
                    val elapsed = ev.eventTime - downTimeMs
                    val dx = abs(ev.x - downX)
                    val dy = abs(ev.y - downY)
                    val isShortTap = !touchMoved &&
                        dx < touchSlop.coerceAtLeast(18f) &&
                        dy < touchSlop.coerceAtLeast(18f) &&
                        elapsed < longPressTimeoutMs &&
                        !selectionMutatedDuringGesture

                    if (isShortTap) {
                        // Cancel Chromium's pending long-press timer scheduled at ACTION_DOWN.
                        // Returning true here swallows ACTION_UP; without ACTION_CANCEL,
                        // WebView fires a phantom long-press ~500ms later and selects the word.
                        cancelWebViewTouch(ev)
                        if (selectionAtDown || activeSelection) {
                            clearSelection()
                            return@setOnTouchListener true
                        }
                        val tapFrac = ev.x / width.coerceAtLeast(1)
                        if (jsReady && chapterHighlights.isNotEmpty()) {
                            val dpr = pageDpr.coerceAtLeast(1f)
                            val cssX = ev.x / dpr
                            val cssY = ev.y / dpr
                            evaluateJavascript(
                                "window.__pl&&window.__pl.hitTestHighlight($cssX,$cssY)"
                            ) { raw ->
                                if (released) return@evaluateJavascript
                                val hit = parseHighlightHit(raw)
                                if (hit != null) {
                                    onHighlightTapped?.invoke(hit)
                                } else if (!activeSelection) {
                                    dispatchTapZone(tapFrac)
                                }
                            }
                        } else {
                            dispatchTapZone(tapFrac)
                        }
                        return@setOnTouchListener true
                    }
                }
            }
            false
        }
    }

    private fun cancelWebViewTouch(ev: MotionEvent) {
        val cancel = MotionEvent.obtain(ev)
        cancel.action = MotionEvent.ACTION_CANCEL
        super.onTouchEvent(cancel)
        cancel.recycle()
    }

    override fun startActionMode(callback: ActionMode.Callback?): ActionMode? {
        if (callback == null) return null
        return super.startActionMode(wrapSuppressingCallback(callback))
    }

    override fun startActionMode(callback: ActionMode.Callback?, type: Int): ActionMode? {
        if (callback == null) return null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && type == ActionMode.TYPE_FLOATING) {
            return super.startActionMode(wrapSuppressingCallback2(callback), type)
        }
        return super.startActionMode(wrapSuppressingCallback(callback), type)
    }

    /**
     * Keeps Chromium's native draggable selection handles active while clearing Android's
     * duplicate floating Cut/Copy/Share toolbar so Paperlight's themed bar owns the actions.
     */
    private fun wrapSuppressingCallback(delegate: ActionMode.Callback): ActionMode.Callback {
        return object : ActionMode.Callback {
            override fun onCreateActionMode(mode: ActionMode?, menu: Menu?): Boolean {
                delegate.onCreateActionMode(mode, menu)
                menu?.clear()
                return true
            }

            override fun onPrepareActionMode(mode: ActionMode?, menu: Menu?): Boolean {
                menu?.clear()
                return true
            }

            override fun onActionItemClicked(mode: ActionMode?, item: MenuItem?): Boolean = false

            override fun onDestroyActionMode(mode: ActionMode?) {
                delegate.onDestroyActionMode(mode)
            }
        }
    }

    @android.annotation.TargetApi(Build.VERSION_CODES.M)
    private fun wrapSuppressingCallback2(delegate: ActionMode.Callback): ActionMode.Callback2 {
        return object : ActionMode.Callback2() {
            override fun onCreateActionMode(mode: ActionMode?, menu: Menu?): Boolean {
                delegate.onCreateActionMode(mode, menu)
                menu?.clear()
                return true
            }

            override fun onPrepareActionMode(mode: ActionMode?, menu: Menu?): Boolean {
                menu?.clear()
                return true
            }

            override fun onActionItemClicked(mode: ActionMode?, item: MenuItem?): Boolean = false

            override fun onDestroyActionMode(mode: ActionMode?) {
                delegate.onDestroyActionMode(mode)
            }

            override fun onGetContentRect(mode: ActionMode?, view: View?, outRect: Rect?) {
                outRect?.setEmpty()
            }
        }
    }

    private fun dispatchTapZone(frac: Float) {
        when (prefs.tapZoneMode) {
            1 -> when {
                frac < 0.25f -> onRequestNextChapter()
                frac > 0.75f -> onRequestPrevChapter()
                else -> onCenterTap()
            }
            2 -> when {
                frac < 0.25f || frac > 0.75f -> onRequestNextChapter()
                else -> onCenterTap()
            }
            else -> when {
                frac < 0.25f -> onRequestPrevChapter()
                frac > 0.75f -> onRequestNextChapter()
                else -> onCenterTap()
            }
        }
    }

    fun renderChapterHtml(rawHtml: String, highlights: List<BookHighlight>? = null) {
        if (released) return
        val hadSelection = activeSelection
        activeSelection = false
        lastSelectedText = ""
        if (hadSelection) {
            onSelectionCleared?.invoke()
        }
        jsReady = false
        chapterHighlights.clear()
        highlights?.forEach { chapterHighlights[it.id] = it }
        pendingScrollToHighlightId = null

        val theme = prefs.effectiveTheme(context)
        lastIsDarkTheme = theme.isDark
        pageDpr = context.resources.displayMetrics.density.coerceAtLeast(1f)
        val bg = String.format("#%06X", 0xFFFFFF and theme.bg)
        val fg = String.format("#%06X", 0xFFFFFF and theme.text)
        val accent = String.format("#%06X", 0xFFFFFF and theme.accent)
        val searchHlBg = String.format(
            "rgba(%d,%d,%d,0.45)",
            android.graphics.Color.red(theme.accent),
            android.graphics.Color.green(theme.accent),
            android.graphics.Color.blue(theme.accent)
        )
        val font = when (prefs.fontFamily) {
            FontFamilyOption.SANS -> "sans-serif"
            FontFamilyOption.CONDENSED -> "'Roboto Condensed', 'Arial Narrow', sans-serif"
            FontFamilyOption.MONO -> "monospace"
            FontFamilyOption.GARAMOND -> "'EB Garamond', Garamond, Georgia, serif"
            FontFamilyOption.BASKERVILLE -> "'Libre Baskerville', Baskerville, Georgia, serif"
            FontFamilyOption.LORA -> "Lora, Georgia, serif"
            FontFamilyOption.CRIMSON -> "'Crimson Pro', 'Minion Pro', Palatino, serif"
            else -> "serif"
        }
        val weight = if (prefs.boldText) "600" else "400"
        val align = if (prefs.justifyText) "justify" else "left"
        val indent = if (prefs.firstLineIndent) "1.4em" else "0"
        val smoothScroll = !prefs.lowRamMode

        val hlColorsCss = HighlightColor.entries.joinToString("\n") { c ->
            val hex = if (theme.isDark) c.darkColorHex else c.colorHex
            val rgba = hexToRgba(hex, if (theme.isDark) 0.58f else 0.62f)
            "mark.pl-hl-${c.key} { background-color:$rgba; }"
        }

        val styled = """
            <!doctype html><html><head><meta name="viewport" content="width=device-width,initial-scale=1"/>
            <style>
              body { background:$bg; color:$fg; font-family:$font; font-weight:$weight; font-size:${prefs.fontSizeSp}px;
                     line-height:${prefs.lineSpacingMult}; margin:${prefs.marginVerticalDp}px ${prefs.marginHorizontalDp}px;
                     text-align:$align; -webkit-user-select:text; user-select:text; }
              p { text-indent:$indent; margin:0 0 ${prefs.paragraphSpacingDp}px 0; }
              h1,h2,h3 { line-height:1.25; margin:0.9em 0 0.45em 0; }
              blockquote { border-left:3px solid $accent; margin:1em 0; padding:0.2em 1em; font-style:italic; }
              img { max-width:100%; height:auto; }
              pre,code { font-family:monospace; font-size:0.9em; }
              table { border-collapse:collapse; width:100%; }
              td,th { border:1px solid $accent; padding:4px; }
              mark.search-hl { background-color:$searchHlBg; color:inherit; padding:0; margin:0; border:0; border-radius:2px; line-height:inherit; font:inherit; display:inline; }
              mark.pl-hl { color:inherit; padding:0; margin:0; border:0; border-radius:2px; line-height:inherit; font:inherit; display:inline; }
              $hlColorsCss
            </style></head><body><div id="pl-root">$rawHtml</div>
            <script>${buildBridgeJs(smoothScroll)}</script>
            </body></html>
        """.trimIndent()
        setBackgroundColor(theme.bg)
        loadDataWithBaseURL(null, styled, "text/html", "UTF-8", null)
    }

    fun setHighlights(highlights: List<BookHighlight>) {
        if (released) return
        chapterHighlights.clear()
        for (hl in highlights) {
            chapterHighlights[hl.id] = hl
        }
        if (jsReady) {
            flushHighlightsToJs()
        }
    }

    fun addOrUpdateHighlight(highlight: BookHighlight) {
        if (released) return
        chapterHighlights[highlight.id] = highlight
        if (jsReady) {
            flushHighlightsToJs()
        }
    }

    fun removeHighlight(id: Long) {
        if (released) return
        val removed = chapterHighlights.remove(id) != null
        if (removed && jsReady) {
            evaluateJavascript("window.__pl&&window.__pl.removeHighlight($id)", null)
        }
    }

    fun scrollToHighlight(id: Long) {
        if (released) return
        if (jsReady) {
            dispatchScrollToHighlight(id)
        } else {
            pendingScrollToHighlightId = id
        }
    }

    fun clearSelection() {
        val wasActive = activeSelection
        activeSelection = false
        lastSelectedText = ""
        if (jsReady && !released) {
            evaluateJavascript("window.__pl&&window.__pl.clearSelection()", null)
        }
        if (wasActive) {
            onSelectionCleared?.invoke()
        }
    }

    fun getSelectedText(): String = lastSelectedText

    fun hasActiveSelection(): Boolean = activeSelection

    private fun dispatchScrollToHighlight(id: Long) {
        evaluateJavascript("window.__pl&&window.__pl.scrollToHighlight($id)", null)
    }

    private fun flushHighlightsToJs() {
        if (released || !jsReady) return
        val arr = JSONArray()
        for (hl in chapterHighlights.values) {
            arr.put(
                JSONObject().apply {
                    put("id", hl.id)
                    put("q", hl.quoteText)
                    put("pre", hl.prefixContext)
                    put("suf", hl.suffixContext)
                    put("s", hl.startOffset)
                    put("e", hl.endOffset)
                    put("c", HighlightColor.fromKey(hl.colorKey).key)
                }
            )
        }
        val payload = arr.toString()
            .replace("\u2028", "\\u2028")
            .replace("\u2029", "\\u2029")
        evaluateJavascript("window.__pl&&window.__pl.setHighlights($payload)", null)
    }

    private fun parseHighlightHit(raw: String?): HighlightTapInfo? {
        if (raw.isNullOrBlank() || raw == "null") return null
        return try {
            val obj = JSONObject(raw)
            val id = obj.optLong("id", -1L)
            if (id < 0L) return null
            val dpr = obj.optDouble("dpr", pageDpr.toDouble()).toFloat().coerceAtLeast(1f)
            pageDpr = dpr
            val rect = clampRectToView(
                obj.optDouble("l", 0.0).toFloat() * dpr,
                obj.optDouble("t", 0.0).toFloat() * dpr,
                obj.optDouble("r", 0.0).toFloat() * dpr,
                obj.optDouble("b", 0.0).toFloat() * dpr
            )
            HighlightTapInfo(id, rect)
        } catch (_: Throwable) {
            null
        }
    }

    private fun clampRectToView(left: Float, top: Float, right: Float, bottom: Float): RectF {
        val w = width.toFloat().coerceAtLeast(1f)
        val h = height.toFloat().coerceAtLeast(1f)
        val l = left.coerceIn(0f, w)
        val r = right.coerceIn(l, w)
        val t = top.coerceIn(0f, h)
        val b = bottom.coerceIn(t, h)
        return RectF(l, t, r, b)
    }

    private fun hexToRgba(hex: String, alpha: Float): String {
        val c = try {
            android.graphics.Color.parseColor(hex)
        } catch (_: Throwable) {
            android.graphics.Color.parseColor("#FFE066")
        }
        return String.format(
            java.util.Locale.US,
            "rgba(%d,%d,%d,%.2f)",
            android.graphics.Color.red(c),
            android.graphics.Color.green(c),
            android.graphics.Color.blue(c),
            alpha
        )
    }

    private inner class JsBridge {
        @JavascriptInterface
        fun onReady() {
            mainHandler.post {
                if (released) return@post
                jsReady = true
                flushHighlightsToJs()
                pendingScrollToHighlightId?.let { id ->
                    pendingScrollToHighlightId = null
                    dispatchScrollToHighlight(id)
                }
            }
        }

        @JavascriptInterface
        fun onSelectionChanged(json: String) {
            mainHandler.post {
                if (released) return@post
                try {
                    val obj = JSONObject(json)
                    val quote = obj.optString("quote", "")
                    if (quote.isBlank()) {
                        if (activeSelection) {
                            activeSelection = false
                            lastSelectedText = ""
                            onSelectionCleared?.invoke()
                        }
                        return@post
                    }
                    val dpr = obj.optDouble("dpr", pageDpr.toDouble()).toFloat().coerceAtLeast(1f)
                    pageDpr = dpr
                    val rect = clampRectToView(
                        obj.optDouble("l", 0.0).toFloat() * dpr,
                        obj.optDouble("t", 0.0).toFloat() * dpr,
                        obj.optDouble("r", 0.0).toFloat() * dpr,
                        obj.optDouble("b", 0.0).toFloat() * dpr
                    )
                    selectionMutatedDuringGesture = true
                    activeSelection = true
                    lastSelectedText = quote
                    onTextSelected?.invoke(
                        TextSelectionInfo(
                            quoteText = quote,
                            prefixContext = obj.optString("pre", ""),
                            suffixContext = obj.optString("suf", ""),
                            startOffset = obj.optInt("s", 0),
                            endOffset = obj.optInt("e", 0),
                            rect = rect
                        )
                    )
                } catch (_: Throwable) {
                }
            }
        }

        @JavascriptInterface
        fun onSelectionCleared() {
            mainHandler.post {
                if (released) return@post
                if (activeSelection) {
                    activeSelection = false
                    lastSelectedText = ""
                    onSelectionCleared?.invoke()
                }
            }
        }
    }

    private fun buildBridgeJs(smoothScroll: Boolean): String {
        val behavior = if (smoothScroll) "smooth" else "auto"
        return """
(function(){
  if (window.__pl) return;
  var root = document.getElementById('pl-root') || document.body;
  var selTimer = null;
  var lastSig = '';
  var SKIP = {SCRIPT:1, STYLE:1, NOSCRIPT:1, TEXTAREA:1};
  var CTX = 40;

  function collectTextNodes() {
    var nodes = [];
    var total = 0;
    var w = document.createTreeWalker(root, NodeFilter.SHOW_TEXT, {
      acceptNode: function(n) {
        var p = n.parentNode;
        while (p && p !== root) {
          if (SKIP[p.tagName]) return NodeFilter.FILTER_REJECT;
          p = p.parentNode;
        }
        return n.nodeValue && n.nodeValue.length ? NodeFilter.FILTER_ACCEPT : NodeFilter.FILTER_SKIP;
      }
    });
    var cur;
    while ((cur = w.nextNode())) {
      var len = cur.nodeValue.length;
      nodes.push({n: cur, s: total, e: total + len});
      total += len;
    }
    return {nodes: nodes, total: total};
  }

  function fullText(idx) {
    var parts = new Array(idx.nodes.length);
    for (var i = 0; i < idx.nodes.length; i++) parts[i] = idx.nodes[i].n.nodeValue;
    return parts.join('');
  }

  function offsetForPoint(idx, node, off) {
    for (var i = 0; i < idx.nodes.length; i++) {
      var item = idx.nodes[i];
      if (item.n === node) return item.s + off;
    }
    var r = document.createRange();
    r.selectNodeContents(root);
    try { r.setEnd(node, off); } catch (e) { return -1; }
    return r.toString().length;
  }

  function unwrapHighlights(onlyId) {
    var sel = onlyId != null ? 'mark.pl-hl[data-hl-id="' + onlyId + '"]' : 'mark.pl-hl';
    var marks = root.querySelectorAll(sel);
    if (!marks.length) return;
    var parents = [];
    for (var i = 0; i < marks.length; i++) {
      var m = marks[i];
      var p = m.parentNode;
      if (!p) continue;
      if (parents.indexOf(p) === -1) parents.push(p);
      while (m.firstChild) p.insertBefore(m.firstChild, m);
      p.removeChild(m);
    }
    for (var j = 0; j < parents.length; j++) {
      try { parents[j].normalize(); } catch (e) {}
    }
  }

  function resolveAnchor(text, hl) {
    var q = hl.q || '';
    if (!q.length) return null;
    var s = typeof hl.s === 'number' ? hl.s : -1;
    var e = typeof hl.e === 'number' ? hl.e : -1;
    if (s >= 0 && e > s && e <= text.length && text.slice(s, e) === q) {
      return {s: s, e: e};
    }
    var pre = hl.pre || '';
    var suf = hl.suf || '';
    if (pre.length || suf.length) {
      var ctxNeedle = pre + q + suf;
      var ci = text.indexOf(ctxNeedle, Math.max(0, s - pre.length - 64));
      if (ci < 0) ci = text.indexOf(ctxNeedle);
      if (ci >= 0) return {s: ci + pre.length, e: ci + pre.length + q.length};
    }
    var best = -1;
    var bestDist = 1e9;
    var from = 0;
    var idx;
    while ((idx = text.indexOf(q, from)) >= 0) {
      var dist = s >= 0 ? Math.abs(idx - s) : idx;
      if (dist < bestDist) {
        bestDist = dist;
        best = idx;
      }
      from = idx + 1;
      if (s < 0) break;
    }
    if (best >= 0) return {s: best, e: best + q.length};
    return null;
  }

  function wrapRange(nodes, start, end, id, colorKey) {
    // Walk backward across overlapping text nodes so earlier offsets stay untouched.
    for (var i = nodes.length - 1; i >= 0; i--) {
      var item = nodes[i];
      if (item.e <= start || item.s >= end) continue;
      var node = item.n;
      var localS = Math.max(0, start - item.s);
      var localE = Math.min(item.e - item.s, end - item.s);
      if (localE <= localS || !node.parentNode) continue;
      var target = node;
      if (localE < target.nodeValue.length) target.splitText(localE);
      if (localS > 0) target = target.splitText(localS);
      if (!target.parentNode) continue;
      var mark = document.createElement('mark');
      mark.className = 'pl-hl pl-hl-' + (colorKey || 'yellow');
      mark.setAttribute('data-hl-id', String(id));
      target.parentNode.insertBefore(mark, target);
      mark.appendChild(target);
    }
  }

  function setHighlights(list) {
    unwrapHighlights(null);
    if (!list || !list.length) return;
    var idx = collectTextNodes();
    if (!idx.nodes.length) return;
    var text = fullText(idx);
    var resolved = [];
    for (var i = 0; i < list.length; i++) {
      var hl = list[i];
      var r = resolveAnchor(text, hl);
      if (r && r.e > r.s) {
        resolved.push({id: hl.id, s: r.s, e: r.e, c: hl.c});
      }
    }
    if (!resolved.length) return;
    // Wrap from end to start so DOM splits never shift earlier offsets.
    resolved.sort(function(a, b) { return b.s - a.s || b.e - a.e; });
    var minStart = 1e9;
    for (var j = 0; j < resolved.length; j++) {
      var cur = resolved[j];
      var clampedEnd = Math.min(cur.e, minStart);
      if (clampedEnd > cur.s) {
        wrapRange(idx.nodes, cur.s, clampedEnd, cur.id, cur.c);
        minStart = Math.min(minStart, cur.s);
      }
    }
  }

  function removeHighlight(id) {
    unwrapHighlights(id);
  }

  function scrollToHighlight(id) {
    var el = root.querySelector('mark.pl-hl[data-hl-id="' + id + '"]');
    if (el && el.scrollIntoView) {
      el.scrollIntoView({block: 'center', behavior: '$behavior'});
    }
  }

  function hitTestHighlight(cssX, cssY) {
    var els = document.elementsFromPoint ? document.elementsFromPoint(cssX, cssY) : [];
    var mark = null;
    for (var i = 0; i < els.length; i++) {
      var el = els[i];
      if (el && el.closest) {
        var found = el.closest('mark.pl-hl');
        if (found) { mark = found; break; }
      }
    }
    if (!mark) {
      var single = document.elementFromPoint(cssX, cssY);
      if (single && single.closest) mark = single.closest('mark.pl-hl');
    }
    if (!mark) return null;
    var id = parseInt(mark.getAttribute('data-hl-id'), 10);
    if (isNaN(id)) return null;
    var rect = mark.getBoundingClientRect();
    return {id: id, l: rect.left, t: rect.top, r: rect.right, b: rect.bottom, dpr: window.devicePixelRatio || 1};
  }

  function emitSelection() {
    var sel = window.getSelection();
    if (!sel || sel.isCollapsed || sel.rangeCount === 0) {
      if (lastSig !== '') {
        lastSig = '';
        if (window.$BRIDGE_NAME) window.$BRIDGE_NAME.onSelectionCleared();
      }
      return;
    }
    var range = sel.getRangeAt(0);
    var quote = sel.toString().trim();
    if (!quote.length) {
      if (lastSig !== '') {
        lastSig = '';
        if (window.$BRIDGE_NAME) window.$BRIDGE_NAME.onSelectionCleared();
      }
      return;
    }
    var rect = range.getBoundingClientRect();
    var idx = collectTextNodes();
    var text = fullText(idx);
    var s = offsetForPoint(idx, range.startContainer, range.startOffset);
    var e = offsetForPoint(idx, range.endContainer, range.endOffset);
    if (s > e) { var tmp = s; s = e; e = tmp; }
    var pre = s > 0 ? text.slice(Math.max(0, s - CTX), s) : '';
    var suf = e >= 0 && e < text.length ? text.slice(e, Math.min(text.length, e + CTX)) : '';
    var dpr = window.devicePixelRatio || 1;
    var sig = s + ':' + e + ':' + quote.slice(0, 24) + ':' + Math.round(rect.top);
    lastSig = sig;
    if (window.$BRIDGE_NAME) {
      window.$BRIDGE_NAME.onSelectionChanged(JSON.stringify({
        quote: quote, pre: pre, suf: suf, s: Math.max(0, s), e: Math.max(0, e),
        l: rect.left, t: rect.top, r: rect.right, b: rect.bottom, dpr: dpr
      }));
    }
  }

  function onSelChange() {
    if (selTimer) clearTimeout(selTimer);
    selTimer = setTimeout(emitSelection, 120);
  }

  function clearSelection() {
    if (selTimer) { clearTimeout(selTimer); selTimer = null; }
    lastSig = '';
    var sel = window.getSelection();
    if (sel && sel.removeAllRanges) sel.removeAllRanges();
  }

  function cleanup() {
    if (selTimer) { clearTimeout(selTimer); selTimer = null; }
    document.removeEventListener('selectionchange', onSelChange);
  }

  document.addEventListener('selectionchange', onSelChange);
  window.addEventListener('pagehide', cleanup);

  window.__pl = {
    setHighlights: setHighlights,
    removeHighlight: removeHighlight,
    scrollToHighlight: scrollToHighlight,
    hitTestHighlight: hitTestHighlight,
    clearSelection: clearSelection,
    cleanup: cleanup
  };

  if (window.$BRIDGE_NAME) window.$BRIDGE_NAME.onReady();
})();
        """.trimIndent()
    }

    fun release() {
        released = true
        jsReady = false
        mainHandler.removeCallbacksAndMessages(null)
        try {
            evaluateJavascript("window.__pl&&window.__pl.cleanup&&window.__pl.cleanup()", null)
        } catch (_: Throwable) {
        }
        try {
            removeJavascriptInterface(BRIDGE_NAME)
        } catch (_: Throwable) {
        }
        onTextSelected = null
        onSelectionCleared = null
        onHighlightTapped = null
        chapterHighlights.clear()
        stopLoading()
        loadUrl("about:blank")
        clearHistory()
        destroy()
    }

    companion object {
        private const val BRIDGE_NAME = "PaperlightBridge"
    }
}
