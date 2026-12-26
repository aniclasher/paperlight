package org.paperlight.reader.ui

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import org.paperlight.reader.PaperlightApp
import org.paperlight.reader.R
import org.paperlight.reader.data.EngineMode
import org.paperlight.reader.data.LocalBackupManager
import org.paperlight.reader.data.PageTurnMode
import org.paperlight.reader.data.ReadingTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class SettingsActivity : Activity() {

    private val app by lazy { PaperlightApp.instance }
    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var content: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
    }

    private fun buildUi() {
        val theme = app.prefs.effectiveTheme(this)
        UiUtils.applySystemBars(this, theme)
        val pad = UiUtils.dp(this, 18f)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(theme.bg)
        }

        // Top Bar
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(UiUtils.dp(this@SettingsActivity, 8f), UiUtils.dp(this@SettingsActivity, 12f), pad, UiUtils.dp(this@SettingsActivity, 8f))
        }
        top.addView(UiUtils.iconButton(this, R.drawable.ic_back, theme.text) { finish() })
        top.addView(TextView(this).apply {
            text = "Settings"
            textSize = 21f
            typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
            setTextColor(theme.text)
            setPadding(UiUtils.dp(this@SettingsActivity, 8f), 0, 0, 0)
        })
        root.addView(top)

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, UiUtils.dp(this@SettingsActivity, 6f), pad, UiUtils.dp(this@SettingsActivity, 32f))
        }

        // --- APPEARANCE & DARK MODE ---
        addSectionHeader("APPEARANCE & DARK MODE", theme)
        addSwitchCard(
            "Follow System Dark Mode",
            "Automatically switch between your chosen light and dark reading themes based on Android's system setting.",
            app.prefs.followSystemDark,
            theme
        ) { checked ->
            app.prefs.followSystemDark = checked
            buildUi()
        }
        val swatchGrid = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = UiUtils.dp(this@SettingsActivity, 6f)
            }
        }
        val allThemes = ReadingTheme.entries
        for (rowStart in allThemes.indices step 3) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = UiUtils.dp(this@SettingsActivity, 8f)
                }
            }
            for (c in 0 until 3) {
                val t = allThemes.getOrNull(rowStart + c) ?: continue
                val selected = theme == t
                val tile = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    background = UiUtils.roundedBg(
                        t.bg, 12f, this@SettingsActivity,
                        if (selected) theme.accent else t.divider,
                        if (selected) 2.5f else 1f
                    )
                    setPadding(UiUtils.dp(this@SettingsActivity, 8f), UiUtils.dp(this@SettingsActivity, 12f), UiUtils.dp(this@SettingsActivity, 8f), UiUtils.dp(this@SettingsActivity, 12f))
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (c < 2) rightMargin = UiUtils.dp(this@SettingsActivity, 8f)
                    }
                    setOnClickListener {
                        app.prefs.theme = t
                        if (t.isDark) app.prefs.preferredDarkTheme = t else app.prefs.preferredLightTheme = t
                        buildUi()
                    }
                }
                tile.addView(TextView(this).apply {
                    text = "Aa"
                    textSize = 18f
                    typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
                    setTextColor(t.text)
                })
                tile.addView(TextView(this).apply {
                    text = t.displayName
                    textSize = 10.5f
                    setTextColor(t.muted)
                    setPadding(0, UiUtils.dp(this@SettingsActivity, 3f), 0, 0)
                })
                row.addView(tile)
            }
            swatchGrid.addView(row)
        }
        content.addView(swatchGrid)

        // --- UI & LAYOUT CUSTOMIZATION ---
        addSectionHeader("UI & LAYOUT CUSTOMIZATION", theme)
        addSegmentedCard(
            "Bookshelf Grid Columns",
            "Choose how many book covers appear per row in grid view (tip: long-press the grid icon on the bookshelf for quick access).",
            listOf("Auto" to 0, "2" to 2, "3" to 3, "4" to 4),
            app.prefs.gridColumns,
            theme
        ) { chosen ->
            app.prefs.gridColumns = chosen
            buildUi()
        }
        addSegmentedCard(
            "Grid Card Density",
            "Compact hides book titles under covers for maximum shelf space; Standard and Spacious show titles.",
            listOf("Compact" to 0, "Standard" to 1, "Spacious" to 2),
            app.prefs.cardDensity,
            theme
        ) { chosen ->
            app.prefs.cardDensity = chosen
            buildUi()
        }
        addSegmentedCard(
            "Navigation Bar Position",
            "Place Library / Favorites / History tabs at the bottom or top of the bookshelf.",
            listOf("Bottom" to 0, "Top" to 1),
            app.prefs.navBarPosition,
            theme
        ) { chosen ->
            app.prefs.navBarPosition = chosen
            buildUi()
        }
        addSegmentedCard(
            "Add (+) Button Position",
            "Reposition the Add button to the bottom-right, bottom-left, or inside the top bar.",
            listOf("Right" to 0, "Left" to 1, "Top Bar" to 2),
            app.prefs.fabPosition,
            theme
        ) { chosen ->
            app.prefs.fabPosition = chosen
            buildUi()
        }
        addSegmentedCard(
            "Reader Status Strip Position",
            "Move the chapter, percentage, clock & battery strip to the bottom or top of the reader.",
            listOf("Bottom" to 0, "Top" to 1),
            app.prefs.statusStripPosition,
            theme
        ) { chosen ->
            app.prefs.statusStripPosition = chosen
            buildUi()
        }
        addSegmentedCard(
            "Reader Tap Zones",
            "Standard (Left=Prev, Right=Next), Inverted (Left=Next, Right=Prev), or One-Handed (Both edges=Next, swipe for Prev).",
            listOf("Standard" to 0, "Inverted" to 1, "One-Hand" to 2),
            app.prefs.tapZoneMode,
            theme
        ) { chosen ->
            app.prefs.tapZoneMode = chosen
            buildUi()
        }
        addSegmentedCard(
            "Continue Reading Button",
            "Choose a compact floating button above the + Add button, the classic large card at the top, or hide it.",
            listOf("Floating" to 0, "Top Card" to 1, "Hidden" to 2),
            app.prefs.continueReadingStyle,
            theme
        ) { chosen ->
            app.prefs.continueReadingStyle = chosen
            buildUi()
        }
        addSwitchCard("Show Author on Grid Cards", "Display author names under book titles in grid view.", app.prefs.showGridAuthor, theme) {
            app.prefs.showGridAuthor = it
        }
        addSwitchCard("Show Progress Badge on Covers", "Display the reading percentage pill on grid book covers.", app.prefs.showCoverProgressBadge, theme) {
            app.prefs.showCoverProgressBadge = it
        }
        addSwitchCard("Show Format Tag on Covers", "Display EPUB / PDF / CBZ tags in the top-left corner of grid covers.", app.prefs.showCoverFormatBadge, theme) {
            app.prefs.showCoverFormatBadge = it
        }
        addSwitchCard("Show Header Subtitle", "Display the engine/offline status line under the Paperlight title.", app.prefs.showHeaderSubtitle, theme) {
            app.prefs.showHeaderSubtitle = it
        }

        // --- LOCAL BACKUP & RESTORE ---
        addSectionHeader("LOCAL BACKUP & RESTORE", theme)
        val backupCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = UiUtils.roundedBg(theme.surface, 14f, this@SettingsActivity, theme.divider, 1f)
            setPadding(UiUtils.dp(this@SettingsActivity, 14f), UiUtils.dp(this@SettingsActivity, 12f), UiUtils.dp(this@SettingsActivity, 14f), UiUtils.dp(this@SettingsActivity, 14f))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = UiUtils.dp(this@SettingsActivity, 8f)
            }
        }
        backupCard.addView(TextView(this).apply {
            text = "Offline Local Backup (.json)"
            textSize = 14f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setTextColor(theme.text)
        })
        backupCard.addView(TextView(this).apply {
            text = "Save or restore your libraries, books, reading progress, favorites, bookmarks, reading history, and UI/reader settings to a local JSON file. 100% offline."
            textSize = 12f
            setLineSpacing(0f, 1.3f)
            setTextColor(theme.muted)
            setPadding(0, UiUtils.dp(this@SettingsActivity, 4f), 0, UiUtils.dp(this@SettingsActivity, 12f))
        })
        val backupBtnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        backupBtnRow.addView(TextView(this).apply {
            text = "Export Backup"
            textSize = 12.5f
            gravity = Gravity.CENTER
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setTextColor(Color.WHITE)
            background = UiUtils.rippleBg(theme.accent, Color.argb(55, 255, 255, 255), 10f, this@SettingsActivity)
            setPadding(UiUtils.dp(this@SettingsActivity, 12f), UiUtils.dp(this@SettingsActivity, 10f), UiUtils.dp(this@SettingsActivity, 12f), UiUtils.dp(this@SettingsActivity, 10f))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = UiUtils.dp(this@SettingsActivity, 8f)
            }
            setOnClickListener { launchExportBackup() }
        })
        backupBtnRow.addView(TextView(this).apply {
            text = "Restore Backup"
            textSize = 12.5f
            gravity = Gravity.CENTER
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setTextColor(theme.accent)
            background = UiUtils.rippleBg(
                Color.TRANSPARENT,
                Color.argb(28, Color.red(theme.accent), Color.green(theme.accent), Color.blue(theme.accent)),
                10f,
                this@SettingsActivity,
                theme.accent
            )
            setPadding(UiUtils.dp(this@SettingsActivity, 12f), UiUtils.dp(this@SettingsActivity, 10f), UiUtils.dp(this@SettingsActivity, 12f), UiUtils.dp(this@SettingsActivity, 10f))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { launchRestoreBackup() }
        })
        backupCard.addView(backupBtnRow)
        content.addView(backupCard)

        // --- TEXT ENGINE SECTION ---
        addSectionHeader("TEXT RENDERING ENGINE", theme)
        for (mode in EngineMode.entries) {
            val selected = app.prefs.engineMode == mode
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = UiUtils.rippleBg(
                    theme.surface, Color.argb(26, Color.red(theme.accent), Color.green(theme.accent), Color.blue(theme.accent)),
                    14f, this@SettingsActivity, if (selected) theme.accent else theme.divider
                )
                setPadding(UiUtils.dp(this@SettingsActivity, 14f), UiUtils.dp(this@SettingsActivity, 12f), UiUtils.dp(this@SettingsActivity, 14f), UiUtils.dp(this@SettingsActivity, 12f))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = UiUtils.dp(this@SettingsActivity, 8f)
                }
                setOnClickListener {
                    app.prefs.engineMode = mode
                    buildUi()
                }
            }
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            row.addView(TextView(this).apply {
                text = (if (selected) "●  " else "○  ") + mode.title
                textSize = 14.5f
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                setTextColor(if (selected) theme.accent else theme.text)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            val badgeBg = when (mode) {
                EngineMode.RICH -> Color.parseColor("#2F5D50")
                EngineMode.WEBVIEW -> Color.parseColor("#8C3B3B")
            }
            row.addView(TextView(this).apply {
                text = mode.badge
                textSize = 9.5f
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                setTextColor(Color.WHITE)
                background = UiUtils.roundedBg(badgeBg, 6f, this@SettingsActivity)
                setPadding(UiUtils.dp(this@SettingsActivity, 7f), UiUtils.dp(this@SettingsActivity, 3f), UiUtils.dp(this@SettingsActivity, 7f), UiUtils.dp(this@SettingsActivity, 3f))
            })
            card.addView(row)
            card.addView(TextView(this).apply {
                text = mode.subtitle
                textSize = 12f
                setLineSpacing(0f, 1.3f)
                setTextColor(theme.muted)
                setPadding(0, UiUtils.dp(this@SettingsActivity, 5f), 0, 0)
            })
            content.addView(card)
        }

        // --- PERFORMANCE & 2 GB RAM ---
        addSectionHeader("LOW-RAM PERFORMANCE", theme)
        addSwitchCard(
            "2 GB RAM Safe Mode",
            "Uses RGB_565 bitmaps (50% less RAM), caps cover cache to 6 MB, turns off heavy break strategies, and forces instant page turns.",
            app.prefs.lowRamMode,
            theme
        ) { checked ->
            app.prefs.lowRamMode = checked
            app.coverCache.syncMaxSize()
            if (checked) {
                app.prefs.pageTurnMode = PageTurnMode.INSTANT
                app.coverCache.evictAll()
            }
            buildUi()
        }

        // Live Memory & Storage Diagnostics Card
        val rt = Runtime.getRuntime()
        val usedMb = (rt.totalMemory() - rt.freeMemory()) / (1024L * 1024L)
        val maxMb = rt.maxMemory() / (1024L * 1024L)
        val booksDirBytes = java.io.File(filesDir, "books").walkTopDown().filter { it.isFile }.sumOf { it.length() }
        val coversDirBytes = app.coverCache.coversDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        val diagCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = UiUtils.roundedBg(theme.surface, 14f, this@SettingsActivity, theme.divider, 1f)
            setPadding(UiUtils.dp(this@SettingsActivity, 14f), UiUtils.dp(this@SettingsActivity, 12f), UiUtils.dp(this@SettingsActivity, 14f), UiUtils.dp(this@SettingsActivity, 12f))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = UiUtils.dp(this@SettingsActivity, 8f)
            }
        }
        diagCard.addView(TextView(this).apply {
            text = "Memory & Storage Diagnostics"
            textSize = 13.5f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setTextColor(theme.text)
        })
        diagCard.addView(TextView(this).apply {
            text = """
                App heap used: $usedMb MB / $maxMb MB max
                Device total RAM: ${app.prefs.deviceTotalRamMb} MB${if (app.prefs.isSystemLowRamDevice) " (Low-RAM detected)" else ""}
                Cover cache in RAM: ${app.coverCache.currentSizeKb()} KB
                Stored book copies: ${UiUtils.formatBytes(booksDirBytes)} (zero-copy mode)
                Cover thumbnails: ${UiUtils.formatBytes(coversDirBytes)}
                Active text engine: ${app.prefs.engineMode.title}
            """.trimIndent()
            textSize = 12f
            typeface = Typeface.MONOSPACE
            setLineSpacing(0f, 1.35f)
            setTextColor(theme.muted)
            setPadding(0, UiUtils.dp(this@SettingsActivity, 6f), 0, UiUtils.dp(this@SettingsActivity, 10f))
        })
        diagCard.addView(TextView(this).apply {
            text = "Clear Image Cache"
            textSize = 12.5f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setTextColor(theme.accent)
            background = UiUtils.rippleBg(Color.TRANSPARENT, Color.argb(26, Color.red(theme.accent), Color.green(theme.accent), Color.blue(theme.accent)), 8f, this@SettingsActivity, theme.accent)
            setPadding(UiUtils.dp(this@SettingsActivity, 14f), UiUtils.dp(this@SettingsActivity, 8f), UiUtils.dp(this@SettingsActivity, 14f), UiUtils.dp(this@SettingsActivity, 8f))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setOnClickListener {
                app.coverCache.evictAll()
                System.gc()
                Toast.makeText(this@SettingsActivity, "Cover cache cleared", Toast.LENGTH_SHORT).show()
                buildUi()
            }
        })
        content.addView(diagCard)

        // --- PAGE TURNS & CONTROLS ---
        addSectionHeader("READING & CONTROLS", theme)
        val turnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = UiUtils.dp(this@SettingsActivity, 8f)
            }
        }
        for (m in PageTurnMode.entries) {
            val sel = app.prefs.pageTurnMode == m
            turnRow.addView(TextView(this).apply {
                text = m.label
                textSize = 12.5f
                gravity = Gravity.CENTER
                setTextColor(if (sel) Color.WHITE else theme.text)
                background = UiUtils.roundedBg(if (sel) theme.accent else theme.surface, 10f, this@SettingsActivity, if (sel) 0 else theme.divider, 1f)
                setPadding(0, UiUtils.dp(this@SettingsActivity, 10f), 0, UiUtils.dp(this@SettingsActivity, 10f))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    rightMargin = UiUtils.dp(this@SettingsActivity, 6f)
                }
                setOnClickListener {
                    app.prefs.pageTurnMode = m
                    buildUi()
                }
            })
        }
        content.addView(turnRow)

        addSwitchCard("Use Book Embedded Fonts", "Automatically apply .ttf / .otf fonts bundled inside EPUB files when available.", app.prefs.useBookEmbeddedFonts, theme) {
            app.prefs.useBookEmbeddedFonts = it
        }
        addSwitchCard("Notify Missing Book Fonts", "Alert at the start of a book if its stylesheets reference fonts missing from the file or device.", app.prefs.notifyMissingFonts, theme) {
            app.prefs.notifyMissingFonts = it
        }
        addSwitchCard("Volume Keys Turn Pages", "Use physical volume up/down buttons while reading.", app.prefs.volumeKeysTurnPages, theme) {
            app.prefs.volumeKeysTurnPages = it
        }
        addSwitchCard("Keep Screen On", "Prevent screen timeout while reading a book.", app.prefs.keepScreenOn, theme) {
            app.prefs.keepScreenOn = it
        }
        addSwitchCard("Immersive Fullscreen Mode", "Hide system status and navigation bars while reading; tap center to reveal.", app.prefs.immersiveFullscreen, theme) {
            app.prefs.immersiveFullscreen = it
        }
        addSwitchCard("Show Bottom Progress Bar", "Show a subtle thin reading progress line along the bottom edge.", app.prefs.showProgressBar, theme) {
            app.prefs.showProgressBar = it
        }
        addSwitchCard("Show Status Strip", "Display chapter name, progress %, reading time, clock & battery.", app.prefs.showStatusStrip, theme) {
            app.prefs.showStatusStrip = it
        }
        addSwitchCard("Show Estimated Reading Time", "Show approximate minutes left in the current chapter.", app.prefs.showTimeRemaining, theme) {
            app.prefs.showTimeRemaining = it
        }
        addSwitchCard("Show Clock in Reader", "Include current time in the status strip.", app.prefs.showClock, theme) {
            app.prefs.showClock = it
        }
        addSwitchCard("Show Battery in Reader", "Include battery percentage in the status strip.", app.prefs.showBattery, theme) {
            app.prefs.showBattery = it
        }
        addSwitchCard("CBZ Manga Mode (Right-to-Left)", "Reverse tap zones and horizontal swipes for right-to-left comics/manga.", app.prefs.cbzRtlMode, theme) {
            app.prefs.cbzRtlMode = it
        }
        addSwitchCard("Show History Tab", "Display or hide the reading history tab in the bookshelf.", app.prefs.showHistoryTab, theme) {
            app.prefs.showHistoryTab = it
        }
        content.addView(TextView(this).apply {
            text = "Clear Reading History"
            textSize = 12.5f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setTextColor(theme.accent)
            background = UiUtils.rippleBg(Color.TRANSPARENT, Color.argb(26, Color.red(theme.accent), Color.green(theme.accent), Color.blue(theme.accent)), 8f, this@SettingsActivity, theme.accent)
            setPadding(UiUtils.dp(this@SettingsActivity, 14f), UiUtils.dp(this@SettingsActivity, 9f), UiUtils.dp(this@SettingsActivity, 14f), UiUtils.dp(this@SettingsActivity, 9f))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = UiUtils.dp(this@SettingsActivity, 8f)
            }
            setOnClickListener {
                app.db.clearHistory()
                Toast.makeText(this@SettingsActivity, "Reading history cleared", Toast.LENGTH_SHORT).show()
            }
        })

        // --- PRIVACY & ABOUT ---
        addSectionHeader("PRIVACY & ABOUT", theme)
        val aboutCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = UiUtils.roundedBg(theme.surface, 14f, this@SettingsActivity, theme.divider, 1f)
            setPadding(UiUtils.dp(this@SettingsActivity, 14f), UiUtils.dp(this@SettingsActivity, 14f), UiUtils.dp(this@SettingsActivity, 14f), UiUtils.dp(this@SettingsActivity, 14f))
        }
        aboutCard.addView(TextView(this).apply {
            text = "Paperlight v1.3.2 · Open Source (MIT)"
            textSize = 14f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setTextColor(theme.text)
        })
        aboutCard.addView(TextView(this).apply {
            text = "Built from scratch with zero third-party SDKs, zero Google Play Services, zero ads, zero analytics, and zero INTERNET permission. Optional storage access is only requested if you use Scan Whole Device."
            textSize = 12f
            setLineSpacing(0f, 1.35f)
            setTextColor(theme.muted)
            setPadding(0, UiUtils.dp(this@SettingsActivity, 6f), 0, 0)
        })
        content.addView(aboutCard)

        scroll.addView(content)
        root.addView(scroll)
        setContentView(root)
        UiUtils.applySystemBarPadding(root)
    }

    private fun launchExportBackup() {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/json"
            putExtra(Intent.EXTRA_TITLE, "paperlight-backup-$stamp.json")
        }
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(intent, REQ_EXPORT_BACKUP)
        } catch (_: Throwable) {
            Toast.makeText(this, "No document picker available on this device.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun launchRestoreBackup() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/json", "text/plain", "application/octet-stream"))
        }
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(intent, REQ_RESTORE_BACKUP)
        } catch (_: Throwable) {
            Toast.makeText(this, "No file picker available on this device.", Toast.LENGTH_SHORT).show()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        val uri = data?.data ?: return

        when (requestCode) {
            REQ_EXPORT_BACKUP -> {
                Toast.makeText(this, "Exporting backup…", Toast.LENGTH_SHORT).show()
                app.ioExecutor.execute {
                    try {
                        val stats = LocalBackupManager.exportToUri(this, uri, app.db, app.prefs)
                        mainHandler.post {
                            if (isFinishing || isDestroyed) return@post
                            UiUtils.themedDialog(this, app.prefs.effectiveTheme(this))
                                .setTitle("Backup Saved")
                                .setMessage(
                                    "Saved locally:\n" +
                                        "• ${stats.librariesCount} libraries\n" +
                                        "• ${stats.booksCount} books & reading progress\n" +
                                        "• ${stats.bookmarksCount} bookmarks\n" +
                                        "• ${stats.historyCount} history entries\n" +
                                        "• All UI & reader preferences"
                                )
                                .setPositiveButton("OK", null)
                                .show()
                        }
                    } catch (e: Throwable) {
                        mainHandler.post {
                            if (isFinishing || isDestroyed) return@post
                            Toast.makeText(this, "Backup failed: ${e.message}", Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
            REQ_RESTORE_BACKUP -> {
                Toast.makeText(this, "Restoring backup…", Toast.LENGTH_SHORT).show()
                app.ioExecutor.execute {
                    try {
                        val stats = LocalBackupManager.restoreFromUri(this, uri, app.db, app.prefs)
                        mainHandler.post {
                            if (isFinishing || isDestroyed) return@post
                            buildUi()
                            UiUtils.themedDialog(this, app.prefs.effectiveTheme(this))
                                .setTitle("Backup Restored")
                                .setMessage(
                                    "Restored from local backup:\n" +
                                        "• ${stats.librariesRestored} new libraries\n" +
                                        "• ${stats.booksAdded} books added, ${stats.booksUpdated} updated\n" +
                                        "• ${stats.bookmarksRestored} bookmarks restored\n" +
                                        "• ${stats.historyRestored} history entries restored\n" +
                                        "• Preferences: ${if (stats.prefsRestored) "Restored" else "Unchanged"}"
                                )
                                .setPositiveButton("OK", null)
                                .show()
                        }
                    } catch (e: Throwable) {
                        mainHandler.post {
                            if (isFinishing || isDestroyed) return@post
                            Toast.makeText(this, "Restore failed: ${e.message}", Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
        }
    }

    private fun addSectionHeader(title: String, theme: ReadingTheme) {
        content.addView(TextView(this).apply {
            text = title
            textSize = 11f
            letterSpacing = 0.09f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setTextColor(theme.muted)
            setPadding(UiUtils.dp(this@SettingsActivity, 2f), UiUtils.dp(this@SettingsActivity, 16f), 0, UiUtils.dp(this@SettingsActivity, 8f))
        })
    }

    private fun addSegmentedCard(
        title: String,
        subtitle: String,
        options: List<Pair<String, Int>>,
        selectedValue: Int,
        theme: ReadingTheme,
        onSelect: (Int) -> Unit
    ) {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = UiUtils.roundedBg(theme.surface, 14f, this@SettingsActivity, theme.divider, 1f)
            setPadding(UiUtils.dp(this@SettingsActivity, 14f), UiUtils.dp(this@SettingsActivity, 12f), UiUtils.dp(this@SettingsActivity, 14f), UiUtils.dp(this@SettingsActivity, 12f))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = UiUtils.dp(this@SettingsActivity, 8f)
            }
        }
        card.addView(TextView(this).apply {
            text = title
            textSize = 14f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setTextColor(theme.text)
        })
        card.addView(TextView(this).apply {
            text = subtitle
            textSize = 11.5f
            setLineSpacing(0f, 1.25f)
            setTextColor(theme.muted)
            setPadding(0, UiUtils.dp(this@SettingsActivity, 2f), 0, UiUtils.dp(this@SettingsActivity, 10f))
        })
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        options.forEachIndexed { idx, (label, value) ->
            val sel = value == selectedValue
            row.addView(TextView(this).apply {
                text = label
                textSize = 12f
                gravity = Gravity.CENTER
                typeface = Typeface.create(Typeface.SANS_SERIF, if (sel) Typeface.BOLD else Typeface.NORMAL)
                setTextColor(if (sel) Color.WHITE else theme.text)
                background = UiUtils.roundedBg(
                    if (sel) theme.accent else theme.bg,
                    9f,
                    this@SettingsActivity,
                    if (sel) 0 else theme.divider,
                    1f
                )
                setPadding(0, UiUtils.dp(this@SettingsActivity, 8f), 0, UiUtils.dp(this@SettingsActivity, 8f))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx < options.lastIndex) rightMargin = UiUtils.dp(this@SettingsActivity, 6f)
                }
                setOnClickListener {
                    if (value != selectedValue) onSelect(value)
                }
            })
        }
        card.addView(row)
        content.addView(card)
    }

    private fun addSwitchCard(
        title: String,
        subtitle: String,
        checked: Boolean,
        theme: ReadingTheme,
        onToggle: (Boolean) -> Unit
    ) {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = UiUtils.roundedBg(theme.surface, 14f, this@SettingsActivity, theme.divider, 1f)
            setPadding(UiUtils.dp(this@SettingsActivity, 14f), UiUtils.dp(this@SettingsActivity, 12f), UiUtils.dp(this@SettingsActivity, 12f), UiUtils.dp(this@SettingsActivity, 12f))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = UiUtils.dp(this@SettingsActivity, 8f)
            }
        }
        val textCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = UiUtils.dp(this@SettingsActivity, 10f)
            }
        }
        textCol.addView(TextView(this).apply {
            text = title
            textSize = 14f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setTextColor(theme.text)
        })
        textCol.addView(TextView(this).apply {
            text = subtitle
            textSize = 11.5f
            setLineSpacing(0f, 1.25f)
            setTextColor(theme.muted)
            setPadding(0, UiUtils.dp(this@SettingsActivity, 2f), 0, 0)
        })
        val sw = Switch(this).apply {
            isChecked = checked
            setOnCheckedChangeListener { _, isChecked -> onToggle(isChecked) }
        }
        card.setOnClickListener { sw.toggle() }
        card.addView(textCol)
        card.addView(sw)
        content.addView(card)
    }

    companion object {
        private const val REQ_EXPORT_BACKUP = 3001
        private const val REQ_RESTORE_BACKUP = 3002
    }
}
