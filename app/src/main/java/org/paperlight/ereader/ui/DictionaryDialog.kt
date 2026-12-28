package org.paperlight.ereader.ui

import android.app.Activity
import android.app.Dialog
import android.app.SearchManager
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowInsets
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.paperlight.ereader.R
import org.paperlight.ereader.data.ReadingTheme
import java.net.URLEncoder
import java.util.Locale

/**
 * Offline-first dictionary bottom sheet styled to match Paperlight's active [ReadingTheme].
 *
 * Paperlight intentionally declares NO `INTERNET` permission and makes ZERO network calls.
 * This sheet routes the user's normalized word/phrase to:
 * - Installed device/system dictionary apps (`ACTION_DEFINE`, `colordict`, `ACTION_PROCESS_TEXT`)
 * - Optional in-book search via [onFindInBook]
 * - Explicit user-tapped Wiktionary (`ACTION_VIEW`) or Web Search (`ACTION_WEB_SEARCH`) in external apps
 * - Clipboard copy
 *
 * Typical usage:
 * ```kotlin
 * activeDictDialog = DictionaryDialog.show(
 *     activity = this,
 *     rawText = selectedText,
 *     theme = app.prefs.effectiveTheme(this),
 *     onFindInBook = { query -> openSearchWithQuery(query) }
 * )
 * ```
 */
object DictionaryDialog {

    private const val ACTION_COLORDICT = "colordict.intent.action.SEARCH"
    private const val EXTRA_COLORDICT_QUERY = "EXTRA_QUERY"
    private const val MAX_DISPLAY_HANDLERS = 3

    private val WHITESPACE_REGEX = Regex("\\s+")
    private val TRIM_PUNCT_CHARS = charArrayOf(
        ' ', '\t', '\n', '\r', '\u00A0',
        '.', ',', ';', ':', '!', '?',
        '"', '\'', '“', '”', '‘', '’', '«', '»', '„', '‚', '‹', '›',
        '(', ')', '[', ']', '{', '}', '<', '>',
        '—', '–', '-', '…', '*', '•', '·', '/', '\\', '|', '~', '`'
    )
    private val COMMON_S_CONTRACTIONS = setOf(
        "it's", "that's", "what's", "who's", "where's", "when's", "why's",
        "how's", "he's", "she's", "there's", "here's", "let's", "one's"
    )

    private data class DictHandler(
        val label: String,
        val component: ComponentName,
        val action: String
    )

    /** Trims surrounding quotes/punctuation, collapses whitespace, and strips simple possessives. */
    @JvmStatic
    fun normalizeQuery(raw: String): String {
        var s = raw.replace('\u2019', '\'')
            .replace('\u2018', '\'')
            .replace(WHITESPACE_REGEX, " ")
            .trim(*TRIM_PUNCT_CHARS)
        if (s.isEmpty()) return ""

        if (!s.contains(' ') && s.length > 3 && s.endsWith("'s", ignoreCase = true)) {
            val lower = s.lowercase(Locale.US)
            if (lower !in COMMON_S_CONTRACTIONS) {
                s = s.substring(0, s.length - 2).trim(*TRIM_PUNCT_CHARS)
            }
        }
        return s
    }

    @JvmStatic
    fun show(
        activity: Activity,
        rawText: String,
        theme: ReadingTheme,
        onFindInBook: ((String) -> Unit)? = null,
        onDismiss: (() -> Unit)? = null
    ): Dialog? {
        if (activity.isFinishing || activity.isDestroyed) return null

        val query = normalizeQuery(rawText).ifEmpty { rawText.trim() }
        if (query.isEmpty()) {
            Toast.makeText(activity, "Select a word or phrase to look up.", Toast.LENGTH_SHORT).show()
            return null
        }

        val dialog = Dialog(activity)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setCanceledOnTouchOutside(true)

        val accentRipple = Color.argb(
            32,
            Color.red(theme.accent),
            Color.green(theme.accent),
            Color.blue(theme.accent)
        )
        val accentTintBg = Color.argb(
            if (theme.isDark) 42 else 22,
            Color.red(theme.accent),
            Color.green(theme.accent),
            Color.blue(theme.accent)
        )
        val accentStroke = Color.argb(
            if (theme.isDark) 110 else 80,
            Color.red(theme.accent),
            Color.green(theme.accent),
            Color.blue(theme.accent)
        )
        val mutedRipple = Color.argb(
            26,
            Color.red(theme.text),
            Color.green(theme.text),
            Color.blue(theme.text)
        )

        val sheetShape = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(theme.surface)
            val r = UiUtils.dpF(activity, 20f)
            cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            setStroke(UiUtils.dp(activity, 1f), theme.divider)
        }

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = sheetShape
            val basePadB = UiUtils.dp(activity, 16f)
            setPadding(0, UiUtils.dp(activity, 8f), 0, basePadB)
            setOnApplyWindowInsetsListener { v, insets ->
                val navBottom = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    insets.getInsets(WindowInsets.Type.navigationBars() or WindowInsets.Type.displayCutout()).bottom
                } else {
                    @Suppress("DEPRECATION")
                    insets.systemWindowInsetBottom
                }
                v.setPadding(0, UiUtils.dp(activity, 8f), 0, basePadB + navBottom)
                insets
            }
        }

        // Handle indicator
        root.addView(View(activity).apply {
            background = UiUtils.roundedBg(theme.divider, 2f, activity)
            layoutParams = LinearLayout.LayoutParams(
                UiUtils.dp(activity, 36f),
                UiUtils.dp(activity, 4f)
            ).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = UiUtils.dp(activity, 6f)
            }
        })

        // Header: Selected word/phrase + Close button
        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(
                UiUtils.dp(activity, 20f),
                UiUtils.dp(activity, 4f),
                UiUtils.dp(activity, 10f),
                UiUtils.dp(activity, 10f)
            )
        }
        val titleStack = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleStack.addView(TextView(activity).apply {
            text = query
            textSize = 21f
            typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
            setTextColor(theme.text)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        })
        titleStack.addView(TextView(activity).apply {
            text = "Offline-only — Paperlight never sends data over the internet."
            textSize = 12f
            typeface = Typeface.SANS_SERIF
            setTextColor(theme.muted)
            setPadding(0, UiUtils.dp(activity, 3f), 0, 0)
        })
        header.addView(titleStack)

        val closeBtn = UiUtils.iconButton(activity, R.drawable.ic_close, theme.muted, 40f) {
            dialog.dismiss()
        }
        closeBtn.contentDescription = "Close dictionary"
        header.addView(closeBtn)
        root.addView(header)

        // Hairline divider
        root.addView(View(activity).apply {
            setBackgroundColor(theme.divider)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UiUtils.dp(activity, 1f))
        })

        // Body with clean action rows (capped height for landscape/small screens)
        val screenH = activity.resources.displayMetrics.heightPixels
        val maxBodyH = (screenH * 0.52f).toInt().coerceAtLeast(UiUtils.dp(activity, 200f))
        val body = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(
                UiUtils.dp(activity, 16f),
                UiUtils.dp(activity, 12f),
                UiUtils.dp(activity, 16f),
                UiUtils.dp(activity, 4f)
            )
        }

        // Inline status hint (shown only if a system dictionary lookup isn't available)
        val statusHint = TextView(activity).apply {
            textSize = 12.5f
            typeface = Typeface.SANS_SERIF
            setTextColor(theme.muted)
            setLineSpacing(0f, 1.25f)
            visibility = View.GONE
            setPadding(
                UiUtils.dp(activity, 4f),
                UiUtils.dp(activity, 2f),
                UiUtils.dp(activity, 4f),
                UiUtils.dp(activity, 8f)
            )
        }

        // 1. Installed / System Dictionary handlers
        val discovered = discoverDictionaryHandlers(activity, query)
        if (discovered.isNotEmpty()) {
            for (handler in discovered) {
                body.addView(
                    makeActionRow(
                        ctx = activity,
                        title = handler.label,
                        subtitle = "Installed dictionary app",
                        titleColor = theme.accent,
                        subtitleColor = theme.muted,
                        bgColor = accentTintBg,
                        strokeColor = accentStroke,
                        rippleColor = accentRipple
                    ) {
                        val launched = launchSpecificHandler(activity, handler, query)
                        if (launched) {
                            dialog.dismiss()
                        } else {
                            statusHint.text = "Could not open ${handler.label}. Try another option below."
                            statusHint.visibility = View.VISIBLE
                        }
                    },
                    rowLayoutParams(activity)
                )
            }
        } else {
            body.addView(
                makeActionRow(
                    ctx = activity,
                    title = "System Dictionary",
                    subtitle = "Open in device dictionary or text lookup app",
                    titleColor = theme.accent,
                    subtitleColor = theme.muted,
                    bgColor = accentTintBg,
                    strokeColor = accentStroke,
                    rippleColor = accentRipple
                ) {
                    val launched = launchAnySystemDictionary(activity, query)
                    if (launched) {
                        dialog.dismiss()
                    } else {
                        statusHint.text = "No offline dictionary app found. Install GoldenDict or ColorDict for instant offline definitions, or use Wiktionary below."
                        statusHint.visibility = View.VISIBLE
                    }
                },
                rowLayoutParams(activity)
            )
        }
        body.addView(statusHint)

        // 2. Optional in-book search
        if (onFindInBook != null) {
            body.addView(
                makeActionRow(
                    ctx = activity,
                    title = "Find in Book",
                    subtitle = "Search occurrences across chapters",
                    titleColor = theme.text,
                    subtitleColor = theme.muted,
                    bgColor = Color.TRANSPARENT,
                    strokeColor = theme.divider,
                    rippleColor = mutedRipple
                ) {
                    dialog.dismiss()
                    onFindInBook(query)
                },
                rowLayoutParams(activity)
            )
        }

        // 3. Explicit user-tapped Wiktionary lookup (opens external browser)
        val wordCount = query.split(' ').count { it.isNotEmpty() }
        val isShortQuery = query.length <= 64 && wordCount <= 4
        if (isShortQuery) {
            body.addView(
                makeActionRow(
                    ctx = activity,
                    title = "Look up on Wiktionary",
                    subtitle = "Opens en.wiktionary.org in your browser",
                    titleColor = theme.text,
                    subtitleColor = theme.muted,
                    bgColor = Color.TRANSPARENT,
                    strokeColor = theme.divider,
                    rippleColor = mutedRipple
                ) {
                    openWiktionary(activity, query)
                    dialog.dismiss()
                },
                rowLayoutParams(activity)
            )
        }

        // 4. Explicit user-tapped Web Search (opens user's search app / browser)
        body.addView(
            makeActionRow(
                ctx = activity,
                title = "Web Search",
                subtitle = if (isShortQuery) "Search \"define $query\" externally" else "Search selection externally",
                titleColor = theme.text,
                subtitleColor = theme.muted,
                bgColor = Color.TRANSPARENT,
                strokeColor = theme.divider,
                rippleColor = mutedRipple
            ) {
                openWebSearch(activity, query, isShortQuery)
                dialog.dismiss()
            },
            rowLayoutParams(activity)
        )

        // 5. Copy normalized word/phrase
        body.addView(
            makeActionRow(
                ctx = activity,
                title = if (wordCount > 1) "Copy Selection" else "Copy Word",
                subtitle = "Copy to clipboard",
                titleColor = theme.text,
                subtitleColor = theme.muted,
                bgColor = Color.TRANSPARENT,
                strokeColor = theme.divider,
                rippleColor = mutedRipple
            ) {
                copyToClipboard(activity, query)
                Toast.makeText(activity, "Copied", Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            },
            rowLayoutParams(activity, bottomMarginDp = 0f)
        )

        val scrollView = ScrollView(activity).apply {
            isVerticalScrollBarEnabled = true
            addView(body)
        }
        val bodyWrapper = object : LinearLayout(activity) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val cappedH = MeasureSpec.makeMeasureSpec(maxBodyH, MeasureSpec.AT_MOST)
                super.onMeasure(widthMeasureSpec, cappedH)
            }
        }.apply {
            orientation = LinearLayout.VERTICAL
            addView(scrollView)
        }
        root.addView(bodyWrapper)

        dialog.setContentView(root)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.BOTTOM)
            val screenW = activity.resources.displayMetrics.widthPixels
            val maxW = UiUtils.dp(activity, 520f)
            setLayout(minOf(screenW, maxW), ViewGroup.LayoutParams.WRAP_CONTENT)
            setDimAmount(if (theme.isDark) 0.55f else 0.35f)
        }

        dialog.setOnDismissListener {
            onDismiss?.invoke()
        }

        dialog.show()
        root.requestApplyInsets()
        return dialog
    }

    private fun makeActionRow(
        ctx: Context,
        title: String,
        subtitle: String,
        titleColor: Int,
        subtitleColor: Int,
        bgColor: Int,
        strokeColor: Int,
        rippleColor: Int,
        onClick: () -> Unit
    ): LinearLayout {
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = UiUtils.rippleBg(bgColor, rippleColor, 12f, ctx, strokeColor)
            setPadding(
                UiUtils.dp(ctx, 16f),
                UiUtils.dp(ctx, 11f),
                UiUtils.dp(ctx, 16f),
                UiUtils.dp(ctx, 11f)
            )
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
            addView(TextView(ctx).apply {
                text = title
                textSize = 14.5f
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                setTextColor(titleColor)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
            addView(TextView(ctx).apply {
                text = subtitle
                textSize = 12f
                typeface = Typeface.SANS_SERIF
                setTextColor(subtitleColor)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, UiUtils.dp(ctx, 1f), 0, 0)
            })
        }
    }

    private fun rowLayoutParams(ctx: Context, bottomMarginDp: Float = 8f): LinearLayout.LayoutParams {
        return LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            if (bottomMarginDp > 0f) bottomMargin = UiUtils.dp(ctx, bottomMarginDp)
        }
    }

    private fun discoverDictionaryHandlers(ctx: Context, query: String): List<DictHandler> {
        val pm = ctx.packageManager
        val selfPkg = ctx.packageName
        val seenPackages = HashSet<String>()
        val results = ArrayList<DictHandler>()

        fun collect(intent: Intent, action: String) {
            if (results.size >= MAX_DISPLAY_HANDLERS) return
            val matches: List<ResolveInfo> = try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0))
                } else {
                    @Suppress("DEPRECATION")
                    pm.queryIntentActivities(intent, 0)
                }
            } catch (_: Throwable) {
                emptyList()
            }
            for (info in matches) {
                if (results.size >= MAX_DISPLAY_HANDLERS) break
                val act = info.activityInfo ?: continue
                if (act.packageName == selfPkg) continue
                if (!act.exported) continue
                if (!seenPackages.add(act.packageName)) continue
                val label = try {
                    info.loadLabel(pm).toString().trim().ifEmpty { act.packageName }
                } catch (_: Throwable) {
                    act.packageName
                }
                results.add(DictHandler(label, ComponentName(act.packageName, act.name), action))
            }
        }

        // Priority order: dedicated dictionary actions first, then generic PROCESS_TEXT.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            collect(buildDefineIntent(query), Intent.ACTION_DEFINE)
        }
        collect(buildColorDictIntent(query), ACTION_COLORDICT)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            collect(buildProcessTextIntent(query), Intent.ACTION_PROCESS_TEXT)
        }
        return results
    }

    private fun buildDefineIntent(query: String): Intent {
        val action = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) Intent.ACTION_DEFINE else "android.intent.action.DEFINE"
        return Intent(action).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, query)
        }
    }

    private fun buildColorDictIntent(query: String): Intent {
        return Intent(ACTION_COLORDICT).apply {
            putExtra(EXTRA_COLORDICT_QUERY, query)
            putExtra("EXTRA_FULLSCREEN", false)
            putExtra("EXTRA_GRAVITY", Gravity.BOTTOM)
        }
    }

    private fun buildProcessTextIntent(query: String): Intent {
        val action = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) Intent.ACTION_PROCESS_TEXT else "android.intent.action.PROCESS_TEXT"
        return Intent(action).apply {
            type = "text/plain"
            putExtra("android.intent.extra.PROCESS_TEXT", query)
            putExtra("android.intent.extra.PROCESS_TEXT_READONLY", true)
        }
    }

    private fun launchSpecificHandler(activity: Activity, handler: DictHandler, query: String): Boolean {
        val intent = when (handler.action) {
            ACTION_COLORDICT -> buildColorDictIntent(query)
            Intent.ACTION_DEFINE -> buildDefineIntent(query)
            else -> buildProcessTextIntent(query)
        }.apply {
            component = handler.component
        }
        return try {
            activity.startActivity(intent)
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: Throwable) {
            false
        }
    }

    private fun launchAnySystemDictionary(activity: Activity, query: String): Boolean {
        // 1. Standard Android ACTION_DEFINE (API 29+)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                activity.startActivity(buildDefineIntent(query))
                return true
            } catch (_: ActivityNotFoundException) {
            } catch (_: Throwable) {
            }
        }

        // 2. ColorDict / GoldenDict standard intent
        try {
            activity.startActivity(buildColorDictIntent(query))
            return true
        } catch (_: ActivityNotFoundException) {
        } catch (_: Throwable) {
        }

        // 3. Standard Android ACTION_PROCESS_TEXT chooser (API 23+)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                val chooser = Intent.createChooser(buildProcessTextIntent(query), "Look up \"$query\"")
                activity.startActivity(chooser)
                return true
            } catch (_: ActivityNotFoundException) {
            } catch (_: Throwable) {
            }
        }

        return false
    }

    private fun openWiktionary(activity: Activity, query: String) {
        try {
            val encoded = URLEncoder.encode(query.replace(' ', '_'), "UTF-8").replace("+", "%20")
            val viewIntent = Intent(Intent.ACTION_VIEW, Uri.parse("https://en.wiktionary.org/wiki/$encoded"))
            activity.startActivity(viewIntent)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(activity, "No browser app available.", Toast.LENGTH_SHORT).show()
        } catch (_: Throwable) {
            Toast.makeText(activity, "Could not open Wiktionary.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun openWebSearch(activity: Activity, query: String, addDefinePrefix: Boolean) {
        val searchTerm = if (addDefinePrefix) "define $query" else query
        try {
            val searchIntent = Intent(Intent.ACTION_WEB_SEARCH).apply {
                putExtra(SearchManager.QUERY, searchTerm)
            }
            activity.startActivity(searchIntent)
            return
        } catch (_: ActivityNotFoundException) {
        } catch (_: Throwable) {
        }

        try {
            val encoded = URLEncoder.encode(searchTerm, "UTF-8")
            val viewIntent = Intent(Intent.ACTION_VIEW, Uri.parse("https://duckduckgo.com/?q=$encoded"))
            activity.startActivity(viewIntent)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(activity, "No browser app available.", Toast.LENGTH_SHORT).show()
        } catch (_: Throwable) {
            Toast.makeText(activity, "Could not open web search.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun copyToClipboard(ctx: Context, text: String) {
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText("Paperlight Selection", text))
    }
}
