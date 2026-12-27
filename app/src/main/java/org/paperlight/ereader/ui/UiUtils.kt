package org.paperlight.ereader.ui

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.ImageView
import org.paperlight.ereader.data.ReadingTheme

object UiUtils {

    fun dp(ctx: Context, v: Float): Int =
        (v * ctx.resources.displayMetrics.density + 0.5f).toInt()

    fun dpF(ctx: Context, v: Float): Float =
        v * ctx.resources.displayMetrics.density

    fun roundedBg(color: Int, radiusDp: Float, ctx: Context, strokeColor: Int = 0, strokeDp: Float = 0f): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpF(ctx, radiusDp)
            setColor(color)
            if (strokeColor != 0 && strokeDp > 0f) {
                setStroke(dp(ctx, strokeDp), strokeColor)
            }
        }
    }

    fun rippleBg(baseColor: Int, rippleColor: Int, radiusDp: Float, ctx: Context, strokeColor: Int = 0): Drawable {
        val content = roundedBg(baseColor, radiusDp, ctx, strokeColor, if (strokeColor != 0) 1f else 0f)
        val mask = roundedBg(Color.WHITE, radiusDp, ctx)
        return RippleDrawable(ColorStateList.valueOf(rippleColor), content, mask)
    }

    fun iconButton(ctx: Context, iconRes: Int, tint: Int, sizeDp: Float = 40f, onClick: () -> Unit): ImageView {
        val sz = dp(ctx, sizeDp)
        val pad = dp(ctx, (sizeDp - 22f) / 2f)
        return ImageView(ctx).apply {
            setImageResource(iconRes)
            imageTintList = ColorStateList.valueOf(tint)
            setPadding(pad, pad, pad, pad)
            scaleType = ImageView.ScaleType.FIT_CENTER
            background = rippleBg(Color.TRANSPARENT, Color.argb(40, Color.red(tint), Color.green(tint), Color.blue(tint)), sizeDp / 2f, ctx)
            isClickable = true
            isFocusable = true
            minimumWidth = sz
            minimumHeight = sz
            setOnClickListener { onClick() }
        }
    }

    fun applySystemBars(activity: Activity, theme: ReadingTheme) {
        val w = activity.window
        @Suppress("DEPRECATION")
        w.statusBarColor = theme.bg
        @Suppress("DEPRECATION")
        w.navigationBarColor = theme.bg
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            // Ensure DecorView is installed before calling PhoneWindow.getInsetsController()
            w.decorView
            val ctrl = w.insetsController
            val flag = if (!theme.isDark) {
                WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            } else 0
            ctrl?.setSystemBarsAppearance(
                flag,
                WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            )
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            @Suppress("DEPRECATION")
            var vis = w.decorView.systemUiVisibility
            @Suppress("DEPRECATION")
            vis = if (!theme.isDark) vis or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
            else vis and View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR.inv()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                @Suppress("DEPRECATION")
                vis = if (!theme.isDark) vis or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
                else vis and View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR.inv()
            }
            @Suppress("DEPRECATION")
            w.decorView.systemUiVisibility = vis
        }
    }

    /** Toggles immersive fullscreen cleanly across API 21–35 while preserving light/dark bar appearance. */
    fun applyImmersiveMode(activity: Activity, immersive: Boolean, theme: ReadingTheme) {
        val w = activity.window
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            // Ensure DecorView is installed before calling PhoneWindow.getInsetsController()
            w.decorView
            val ctrl = w.insetsController ?: return
            if (immersive) {
                ctrl.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                ctrl.hide(WindowInsets.Type.systemBars())
            } else {
                ctrl.show(WindowInsets.Type.systemBars())
                applySystemBars(activity, theme)
            }
        } else {
            @Suppress("DEPRECATION")
            val immersiveFlags = View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            @Suppress("DEPRECATION")
            if (immersive) {
                w.decorView.systemUiVisibility = w.decorView.systemUiVisibility or immersiveFlags
            } else {
                w.decorView.systemUiVisibility = w.decorView.systemUiVisibility and immersiveFlags.inv()
                applySystemBars(activity, theme)
            }
        }
    }

    /** Ensures proper status/navigation bar padding on Android 15+ forced edge-to-edge while staying safe on API 21+. */
    fun applySystemBarPadding(view: View) {
        val baseL = view.paddingLeft
        val baseT = view.paddingTop
        val baseR = view.paddingRight
        val baseB = view.paddingBottom
        view.setOnApplyWindowInsetsListener { v, insets ->
            val top: Int
            val bottom: Int
            val left: Int
            val right: Int
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val sb = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                left = sb.left
                top = sb.top
                right = sb.right
                bottom = sb.bottom
            } else {
                @Suppress("DEPRECATION")
                left = insets.systemWindowInsetLeft
                @Suppress("DEPRECATION")
                top = insets.systemWindowInsetTop
                @Suppress("DEPRECATION")
                right = insets.systemWindowInsetRight
                @Suppress("DEPRECATION")
                bottom = insets.systemWindowInsetBottom
            }
            v.setPadding(baseL + left, baseT + top, baseR + right, baseB + bottom)
            insets
        }
        view.requestApplyInsets()
    }

    private val WHITESPACE_REGEX = Regex("\\s+")

    private val COVER_PALETTES = arrayOf(
        intArrayOf(Color.parseColor("#2F5D50"), Color.parseColor("#F7F3EA")),
        intArrayOf(Color.parseColor("#3B4D6B"), Color.parseColor("#F4F6FA")),
        intArrayOf(Color.parseColor("#6E3F3B"), Color.parseColor("#FAF2EF")),
        intArrayOf(Color.parseColor("#544B3E"), Color.parseColor("#F7F2E7")),
        intArrayOf(Color.parseColor("#2C4A52"), Color.parseColor("#EEF6F7")),
        intArrayOf(Color.parseColor("#5C4B68"), Color.parseColor("#F6F1F9")),
        intArrayOf(Color.parseColor("#7A5230"), Color.parseColor("#FCF5EC")),
        intArrayOf(Color.parseColor("#36454F"), Color.parseColor("#F1F4F6"))
    )

    /** Lightweight procedural typographic book cover drawn directly on Canvas — zero bitmaps! */
    class TypoCoverDrawable(
        private val title: String,
        private val author: String,
        private val formatLabel: String
    ) : Drawable() {

        private val palette = COVER_PALETTES[(title.hashCode() and 0x7FFFFFFF) % COVER_PALETTES.size]
        private val titleWords: List<String> = title.split(WHITESPACE_REGEX).filter { it.isNotEmpty() }
        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = palette[0] }
        private val spinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(42, 0, 0, 0) }
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(55, Color.red(palette[1]), Color.green(palette[1]), Color.blue(palette[1]))
            style = Paint.Style.STROKE
            strokeWidth = 2f
        }
        private val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette[1]
            typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
            textAlign = Paint.Align.LEFT
        }
        private val authorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(200, Color.red(palette[1]), Color.green(palette[1]), Color.blue(palette[1]))
            typeface = Typeface.SANS_SERIF
        }
        private val rect = RectF()

        override fun draw(canvas: Canvas) {
            val b = bounds
            val save = canvas.save()
            canvas.clipRect(b)
            rect.set(b)
            val rad = b.width() * 0.055f
            canvas.drawRoundRect(rect, rad, rad, bgPaint)
            // Subtle book spine crease
            canvas.drawRect(b.left.toFloat(), b.top.toFloat(), b.left + b.width() * 0.07f, b.bottom.toFloat(), spinePaint)
            // Editorial inset frame
            val pad = b.width() * 0.12f
            rect.set(b.left + pad, b.top + pad, b.right - pad * 0.8f, b.bottom - pad)
            canvas.drawRoundRect(rect, rad * 0.5f, rad * 0.5f, borderPaint)

            // Compact thumbnail mode (e.g. list & history rows) -> crisp centered monogram
            if (b.width() < 110) {
                val initial = title.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "B"
                titlePaint.textSize = (b.width() * 0.42f).coerceIn(14f, 44f)
                titlePaint.textAlign = Paint.Align.CENTER
                val cx = b.left + b.width() * 0.52f
                val cy = b.top + b.height() * 0.52f - (titlePaint.descent() + titlePaint.ascent()) / 2f
                canvas.drawText(initial, cx, cy, titlePaint)
                authorPaint.textSize = (b.width() * 0.13f).coerceAtLeast(8f)
                authorPaint.textAlign = Paint.Align.CENTER
                canvas.drawText(formatLabel, cx, b.bottom - pad * 1.4f, authorPaint)
                titlePaint.textAlign = Paint.Align.LEFT
                authorPaint.textAlign = Paint.Align.LEFT
                canvas.restoreToCount(save)
                return
            }

            // Format micro label
            val labelSize = (b.width() * 0.075f).coerceAtLeast(10f)
            authorPaint.textSize = labelSize
            canvas.drawText(formatLabel, b.left + pad * 1.45f, b.top + pad * 1.9f, authorPaint)

            // Wrapped title (up to 4 lines; breaks long unbroken tokens cleanly inside bounds)
            val tSize = (b.width() * 0.115f).coerceIn(13f, 28f)
            titlePaint.textSize = tSize
            val maxW = (b.width() - pad * 2.7f).coerceAtLeast(40f)
            val words = titleWords
            val lines = ArrayList<String>()
            var cur = ""
            fun pushWord(word: String) {
                var rem = word
                while (rem.isNotEmpty() && lines.size < 4) {
                    val cand = if (cur.isEmpty()) rem else "$cur $rem"
                    if (titlePaint.measureText(cand) <= maxW) {
                        cur = cand
                        return
                    }
                    if (cur.isNotEmpty()) {
                        lines.add(cur)
                        cur = ""
                    } else {
                        val fit = titlePaint.breakText(rem, true, maxW, null).coerceAtLeast(1)
                        lines.add(rem.substring(0, fit))
                        rem = rem.substring(fit)
                    }
                }
            }
            for (w in words) {
                if (lines.size >= 4) break
                pushWord(w)
            }
            if (cur.isNotEmpty() && lines.size < 4) lines.add(cur)
            var y = b.top + b.height() * 0.37f
            for (line in lines) {
                canvas.drawText(line, b.left + pad * 1.45f, y, titlePaint)
                y += tSize * 1.24f
            }

            // Author at bottom
            val aSize = (b.width() * 0.072f).coerceIn(9f, 16f)
            authorPaint.textSize = aSize
            val aText = if (author.length > 22) author.take(21) + "…" else author
            canvas.drawText(aText, b.left + pad * 1.45f, b.bottom - pad * 1.5f, authorPaint)
            canvas.restoreToCount(save)
        }

        override fun setAlpha(alpha: Int) {
            bgPaint.alpha = alpha
            titlePaint.alpha = alpha
            authorPaint.alpha = alpha
        }

        override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) {
            bgPaint.colorFilter = colorFilter
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
    }

    fun formatBytes(bytes: Long): String {
        return when {
            bytes < 1024L -> "$bytes B"
            bytes < 1024L * 1024L -> "${bytes / 1024L} KB"
            else -> String.format("%.1f MB", bytes / (1024.0 * 1024.0))
        }
    }

    /** Creates an AlertDialog.Builder that matches Paperlight's active dark or light theme. */
    fun themedDialog(ctx: Context, theme: ReadingTheme): android.app.AlertDialog.Builder {
        val styleRes = if (theme.isDark) {
            android.R.style.Theme_Material_Dialog_Alert
        } else {
            android.R.style.Theme_Material_Light_Dialog_Alert
        }
        return android.app.AlertDialog.Builder(ctx, styleRes)
    }
}
