package org.paperlight.ereader.reader

import android.annotation.SuppressLint
import android.content.Context
import android.view.MotionEvent
import android.webkit.WebSettings
import android.webkit.WebView
import org.paperlight.ereader.data.PrefsManager

/**
 * Optional legacy WebView fallback — NEVER instantiated unless the user explicitly selects
 * EngineMode.WEBVIEW in Settings. Keeps low-RAM devices free of Chromium memory overhead
 * under normal Modern Rich reading.
 */
@SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
class WebViewReaderHost(
    context: Context,
    private val prefs: PrefsManager,
    private val onCenterTap: () -> Unit,
    private val onRequestPrevChapter: () -> Unit,
    private val onRequestNextChapter: () -> Unit
) : WebView(context) {

    private var downX = 0f
    private var downY = 0f

    init {
        settings.apply {
            javaScriptEnabled = false
            allowFileAccess = false
            allowContentAccess = false
            cacheMode = WebSettings.LOAD_NO_CACHE
            builtInZoomControls = false
            displayZoomControls = false
            blockNetworkLoads = true // Strictly offline
        }
        isVerticalScrollBarEnabled = false
        setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.x
                    downY = ev.y
                }
                MotionEvent.ACTION_UP -> {
                    val dx = kotlin.math.abs(ev.x - downX)
                    val dy = kotlin.math.abs(ev.y - downY)
                    if (dx < 18f && dy < 18f) {
                        val frac = ev.x / width.coerceAtLeast(1)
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
                        return@setOnTouchListener true
                    }
                }
            }
            false
        }
    }

    fun renderChapterHtml(rawHtml: String) {
        val theme = prefs.effectiveTheme(context)
        val bg = String.format("#%06X", 0xFFFFFF and theme.bg)
        val fg = String.format("#%06X", 0xFFFFFF and theme.text)
        val accent = String.format("#%06X", 0xFFFFFF and theme.accent)
        val font = when (prefs.fontFamily) {
            org.paperlight.ereader.data.FontFamilyOption.SANS -> "sans-serif"
            org.paperlight.ereader.data.FontFamilyOption.CONDENSED -> "'Roboto Condensed', 'Arial Narrow', sans-serif"
            org.paperlight.ereader.data.FontFamilyOption.MONO -> "monospace"
            org.paperlight.ereader.data.FontFamilyOption.GARAMOND -> "'EB Garamond', Garamond, Georgia, serif"
            org.paperlight.ereader.data.FontFamilyOption.BASKERVILLE -> "'Libre Baskerville', Baskerville, Georgia, serif"
            org.paperlight.ereader.data.FontFamilyOption.LORA -> "Lora, Georgia, serif"
            org.paperlight.ereader.data.FontFamilyOption.CRIMSON -> "'Crimson Pro', 'Minion Pro', Palatino, serif"
            else -> "serif"
        }
        val weight = if (prefs.boldText) "600" else "400"
        val align = if (prefs.justifyText) "justify" else "left"
        val indent = if (prefs.firstLineIndent) "1.4em" else "0"
        val styled = """
            <!doctype html><html><head><meta name="viewport" content="width=device-width,initial-scale=1"/>
            <style>
              body { background:$bg; color:$fg; font-family:$font; font-weight:$weight; font-size:${prefs.fontSizeSp}px;
                     line-height:${prefs.lineSpacingMult}; margin:${prefs.marginVerticalDp}px ${prefs.marginHorizontalDp}px;
                     text-align:$align; }
              p { text-indent:$indent; margin:0 0 ${prefs.paragraphSpacingDp}px 0; }
              h1,h2,h3 { line-height:1.25; margin:0.9em 0 0.45em 0; }
              blockquote { border-left:3px solid $accent; margin:1em 0; padding:0.2em 1em; font-style:italic; }
              img { max-width:100%; height:auto; }
              pre,code { font-family:monospace; font-size:0.9em; }
              table { border-collapse:collapse; width:100%; }
              td,th { border:1px solid $accent; padding:4px; }
            </style></head><body>$rawHtml</body></html>
        """.trimIndent()
        setBackgroundColor(theme.bg)
        loadDataWithBaseURL(null, styled, "text/html", "UTF-8", null)
    }

    fun release() {
        stopLoading()
        loadUrl("about:blank")
        clearHistory()
        destroy()
    }
}
